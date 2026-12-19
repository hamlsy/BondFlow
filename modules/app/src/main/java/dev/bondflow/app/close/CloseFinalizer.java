package dev.bondflow.app.close;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import dev.bondflow.app.audit.AuditWriter;

/** 마감 실행 종료 처리: 포트폴리오 결과, 상태 해시, 마감 실행·업무일 상태. */
@Component
public class CloseFinalizer {

    private final CloseDao dao;
    private final StateHasher hasher;
    private final AuditWriter audit;

    public CloseFinalizer(CloseDao dao, StateHasher hasher, AuditWriter audit) {
        this.dao = dao;
        this.hasher = hasher;
        this.audit = audit;
    }

    /** 이 마감 실행에서 완료된 포트폴리오 = 대상 − 보류·실패. */
    public Set<Long> completedPortfolios(long closeRunId, List<Long> scope) {
        Set<Long> done = new LinkedHashSet<>(scope);
        done.removeAll(dao.resultPortfolios(closeRunId));
        return done;
    }

    @Transactional
    public void complete(long closeRunId, List<Long> scope) {
        CloseRun run = dao.findRun(closeRunId).orElseThrow();
        for (Long pid : completedPortfolios(closeRunId, scope)) {
            dao.insertPortfolioResult(closeRunId, pid, "COMPLETED", null, 0, dao.countPostings(closeRunId, pid),
                    hasher.hash(run.basis(), pid));
        }
        int held = dao.countPendingResults(closeRunId);
        String hash = hasher.hash(run.basis());
        dao.finishRun(closeRunId, held > 0 ? "PARTIAL" : "COMPLETED", dao.countPostings(closeRunId), held, hash, null);
        String dayStatus = dao.pendingPortfolios(run.bizDate(), run.basis()).isEmpty() ? "COMPLETED" : "PARTIAL";
        dao.setDayStatus(run.bizDate(), run.basis(), dayStatus);
        audit.write("CLOSE_EXECUTION", Long.toString(closeRunId), "CLOSE_END", null,
                Map.of("status", held > 0 ? "PARTIAL" : "COMPLETED", "dayStatus", dayStatus, "stateHash", hash), null);
    }

    @Transactional
    public void fail(long closeRunId, String reason) {
        CloseRun run = dao.findRun(closeRunId).orElseThrow();
        dao.finishRun(closeRunId, "FAILED", dao.countPostings(closeRunId), dao.countPendingResults(closeRunId), null,
                CloseDao.truncate(reason == null ? "unknown" : reason, 1000));
        dao.setDayStatus(run.bizDate(), run.basis(), "FAILED");
        audit.write("CLOSE_EXECUTION", Long.toString(closeRunId), "CLOSE_FAILED", null, Map.of("status", "FAILED"),
                CloseDao.truncate(reason, 500));
    }
}
