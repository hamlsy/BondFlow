package dev.bondflow.app.close;

import static dev.bondflow.app.config.DbTime.NOW;

import java.sql.Date;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import dev.bondflow.app.audit.AuditWriter;
import dev.bondflow.app.businessday.BusinessDay;
import dev.bondflow.app.businessday.BusinessDayMapper;
import dev.bondflow.app.config.BondFlowProperties;
import dev.bondflow.app.config.CloseProperties;
import dev.bondflow.app.error.ApiException;

/**
 * 마감 시작·재시작·롤백(B9, H1~H3, J6). 마감은 항상 사람이 API로 시작한다.
 *
 * <p>직접 작성: 잠금 순서와 트랜잭션 경계. 시작·재시작·롤백은 business_day 행을 FOR UPDATE NOWAIT로 잠그고
 * 상태를 확인·변경한 뒤 커밋하고, Job 실행은 커밋 뒤에 비동기로 맡긴다. 거래 등록·취소도 같은 행을 잠그므로
 * 입력 마감과 마감 시작이 엇갈리지 않는다. 시작은 직전 영업일 행도 함께(날짜 오름차순) 잠가 직전 영업일의 롤백과 엇갈리지 않는다.
 */
@Service
public class CloseRunService {

    private static final Logger log = LoggerFactory.getLogger(CloseRunService.class);

    private final CloseDao dao;
    private final BusinessDayMapper days;
    private final AuditWriter audit;
    private final JobOperator jobOperator;
    private final JobRepository jobRepository;
    private final Job closeJob;
    private final TransactionTemplate tx;
    private final CloseProperties properties;
    private final String actor;

    public CloseRunService(CloseDao dao, BusinessDayMapper days, AuditWriter audit, JobOperator jobOperator,
                           JobRepository jobRepository, Job closeJob, PlatformTransactionManager txManager, CloseProperties properties,
                           BondFlowProperties bondflow) {
        this.dao = dao;
        this.days = days;
        this.audit = audit;
        this.jobOperator = jobOperator;
        this.jobRepository = jobRepository;
        this.closeJob = closeJob;
        this.tx = new TransactionTemplate(txManager);
        this.properties = properties;
        this.actor = bondflow.actor();
    }

    // ---- 시작 ----

    public CloseRun start(CloseRunRequest req) {
        req.validate();
        List<Long> partial = "PARTIAL".equals(req.scope()) ? List.copyOf(new TreeSet<>(req.portfolioIds())) : null;
        long closeRunId = tx.execute(s -> prepareStart(req, partial));
        launch(closeRunId, partial);
        return dao.findRun(closeRunId).orElseThrow();
    }

    private long prepareStart(CloseRunRequest req, List<Long> partial) {
        LocalDate d = req.bizDate();
        Basis basis = req.basis();
        // 직전 영업일 → 당일 순으로 잠근다. 직전 영업일의 롤백(그 행을 잠금)과 동시에 통과하지 못한다
        LocalDate previous = dao.previousBusinessDay(d);
        if (previous != null) {
            lockNowait(previous);
        }
        BusinessDay day = lockNowait(d);
        if (!day.businessDay()) {
            throw ApiException.conflict("NOT_BUSINESS_DAY", d + " is not a business day");
        }
        if (basis == Basis.EXECUTION && properties.requireIntakeClosed() && day.intakeOpen()) {
            throw ApiException.conflict("INTAKE_OPEN", "intake is still open on " + d);
        }
        if (basis == Basis.SETTLEMENT && !"COMPLETED".equals(day.executionCloseStatus())) {
            throw ApiException.conflict("EXECUTION_CLOSE_NOT_COMPLETED",
                    "execution close is " + day.executionCloseStatus() + " on " + d);
        }
        if (previous != null && !"COMPLETED".equals(dao.dayStatus(previous, basis))) {
            throw ApiException.conflict("PREVIOUS_DAY_NOT_COMPLETED",
                    basis + " close of previous business day " + previous + " is " + dao.dayStatus(previous, basis));
        }
        String status = status(day, basis);
        String expected = partial == null ? "NOT_STARTED" : "PARTIAL";
        if (!expected.equals(status)) {
            throw ApiException.conflict("CLOSE_NOT_STARTABLE",
                    req.scope() + " " + basis + " close needs status " + expected + " but is " + status);
        }
        if (partial != null) {
            Set<Long> pending = dao.pendingPortfolios(d, basis);
            List<Long> notPending = partial.stream().filter(id -> !pending.contains(id)).toList();
            if (!notPending.isEmpty()) {
                throw ApiException.unprocessable("PORTFOLIO_NOT_PENDING",
                        "portfolios not held or failed on " + d + " " + basis + ": " + notPending);
            }
        }
        long closeRunId = dao.insertRun(d, basis, req.scope(), actor, logicVersion());
        dao.setDayStatus(d, basis, "RUNNING");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("bizDate", d.toString());
        after.put("basis", basis.name());
        after.put("scope", req.scope());
        if (partial != null) {
            after.put("portfolioIds", partial);
        }
        audit.write("CLOSE_EXECUTION", Long.toString(closeRunId), "CLOSE_START", null, after, req.reason());
        return closeRunId;
    }

    private void launch(long closeRunId, List<Long> partial) {
        JobParametersBuilder params = new JobParametersBuilder().addLong("closeRunId", closeRunId);
        if (partial != null) {
            params.addString("portfolioIds", partial.stream().map(String::valueOf).collect(Collectors.joining(",")),
                    false);
        }
        JobParameters jobParameters = params.toJobParameters();
        try {
            // job_execution_id는 Job의 beforeJob이 기록한다. 여기서 기록하다 실패하면 도는 Job을 FAILED로 덮어쓰게 된다
            jobOperator.start(closeJob, jobParameters);
        } catch (Exception e) {
            log.error("close {} launch failed", closeRunId, e);
            failLaunch(closeRunId, "launch failed: " + e);
        }
    }

    // ---- 재시작 ----

    public CloseRun restart(long closeRunId, String reason) {
        if (reason != null && reason.length() > 500) {
            throw ApiException.validation(List.of(new ApiException.FieldError("reason", "at most 500 chars")));
        }
        CloseRun run = tx.execute(s -> {
            BusinessDay day = lockNowait(find(closeRunId).bizDate());
            // 잠금을 얻기 전에 읽은 상태는 다른 재시작·롤백이 바꿨을 수 있으므로 다시 읽는다
            CloseRun r = find(closeRunId);
            if (!"FAILED".equals(r.status())) {
                throw ApiException.conflict("CLOSE_NOT_FAILED", "close run " + closeRunId + " is " + r.status());
            }
            // 롤백은 마감 실행의 FAILED를 남겨 두므로 업무일 상태와 최신 실행인지도 본다
            String dayStatus = status(day, r.basis());
            Long latest = dao.latestRunId(r.bizDate(), r.basis());
            if (!"FAILED".equals(dayStatus) || latest == null || latest != closeRunId) {
                throw ApiException.conflict("CLOSE_NOT_FAILED", "close run " + closeRunId + " was superseded: "
                        + r.basis() + " close on " + r.bizDate() + " is " + dayStatus + ", latest run is " + latest);
            }
            if (r.jobExecutionId() == null) {
                throw ApiException.conflict("CLOSE_NOT_FAILED", "close run " + closeRunId + " was never launched");
            }
            dao.markRunRunning(closeRunId);
            dao.setDayStatus(r.bizDate(), r.basis(), "RUNNING");
            audit.write("CLOSE_EXECUTION", Long.toString(closeRunId), "CLOSE_RESTART", Map.of("status", "FAILED"),
                    Map.of("status", "RUNNING"), reason);
            return r;
        });
        try {
            JobExecution failed = jobRepository.getJobExecution(run.jobExecutionId());
            jobOperator.restart(failed);
        } catch (Exception e) {
            log.error("close {} restart failed", closeRunId, e);
            failLaunch(closeRunId, "restart failed: " + e);
        }
        return dao.findRun(closeRunId).orElseThrow();
    }

    private void failLaunch(long closeRunId, String reason) {
        tx.executeWithoutResult(s -> {
            CloseRun r = dao.findRun(closeRunId).orElseThrow();
            dao.finishRun(closeRunId, "FAILED", dao.countPostings(closeRunId), dao.countPendingResults(closeRunId), null,
                    CloseDao.truncate(reason, 1000));
            dao.setDayStatus(r.bizDate(), r.basis(), "FAILED");
        });
    }

    // ---- 롤백 ----

    /**
     * (업무일, 기준) 롤백(A2, H3). 직접 작성: 한 트랜잭션에서 반영 행(거래, 현금흐름) ROLLED_BACK → POSITION을 직전 영업일 스냅샷으로 복원 →
     * BOND_HOLDING_SUMMARY 재계산 → 그날 스냅샷 삭제 → 업무일 상태 NOT_STARTED → 감사.
     */
    public BusinessDay rollback(long closeRunId, String reason) {
        if (reason == null || reason.isBlank()) {
            find(closeRunId);
            throw ApiException.unprocessable("REASON_REQUIRED", "rollback reason is required");
        }
        if (reason.length() > 500) {
            throw ApiException.validation(List.of(new ApiException.FieldError("reason", "at most 500 chars")));
        }
        return tx.execute(s -> {
            CloseRun run = find(closeRunId);
            LocalDate d = run.bizDate();
            Basis basis = run.basis();
            BusinessDay day = lockNowait(d);
            String status = status(day, basis);
            if ("RUNNING".equals(status)) {
                throw ApiException.conflict("CLOSE_ALREADY_RUNNING", basis + " close is running on " + d);
            }
            if ("NOT_STARTED".equals(status)) {
                throw ApiException.conflict("NOTHING_TO_ROLLBACK", basis + " close has not started on " + d);
            }
            Long latest = dao.latestRunId(d, basis);
            if (latest == null || latest != closeRunId) {
                throw ApiException.conflict("NOT_LATEST_CLOSE_RUN",
                        "latest " + basis + " close run on " + d + " is " + latest);
            }
            if (basis == Basis.EXECUTION && !"NOT_STARTED".equals(day.settlementCloseStatus())) {
                throw ApiException.conflict("SETTLEMENT_CLOSE_EXISTS",
                        "settlement close is " + day.settlementCloseStatus() + " on " + d);
            }
            if (dao.laterDayStarted(d, basis)) {
                throw ApiException.conflict("LATER_DAY_CLOSED", "a later " + basis + " close exists after " + d);
            }

            var jdbc = dao.jdbc();
            int postings = jdbc.update("UPDATE trade_posting SET posting_status = 'ROLLED_BACK', rolled_back_by = ? "
                    + "WHERE biz_date = ? AND basis = ? AND posting_status = 'ACTIVE'",
                    closeRunId, Date.valueOf(d), basis.name());
            int cashflows = jdbc.update("UPDATE cashflow_posting SET posting_status = 'ROLLED_BACK', rolled_back_by = ? "
                    + "WHERE payment_date = ? AND basis = ? AND posting_status = 'ACTIVE'",
                    closeRunId, Date.valueOf(d), basis.name());
            jdbc.update("DELETE FROM position WHERE basis = ?", basis.name());
            LocalDate previous = dao.previousBusinessDay(d);
            if (previous != null) {
                jdbc.update("INSERT INTO position (portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date, "
                        + "version, updated_at) SELECT portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date, "
                        + "0, " + NOW + " FROM position_day_snapshot WHERE biz_date = ? AND basis = ?",
                        Date.valueOf(previous), basis.name());
            }
            jdbc.update("DELETE FROM bond_holding_summary WHERE basis = ?", basis.name());
            jdbc.update("INSERT INTO bond_holding_summary (bond_id, basis, total_quantity, version, updated_at) "
                    + "SELECT bond_id, basis, SUM(quantity), 0, " + NOW + " FROM position WHERE basis = ? "
                    + "GROUP BY bond_id, basis", basis.name());
            int snapshots = jdbc.update("DELETE FROM position_day_snapshot WHERE biz_date = ? AND basis = ?",
                    Date.valueOf(d), basis.name());
            dao.setDayStatus(d, basis, "NOT_STARTED");
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("bizDate", d.toString());
            after.put("basis", basis.name());
            after.put("status", "NOT_STARTED");
            after.put("rolledBackPostings", postings);
            after.put("rolledBackCashflows", cashflows);
            after.put("deletedSnapshots", snapshots);
            audit.write("CLOSE_EXECUTION", Long.toString(closeRunId), "ROLLBACK", Map.of("status", status), after,
                    reason);
            return days.findByDate(d);
        });
    }

    // ---- 조회 ----

    public CloseRun find(long closeRunId) {
        return dao.findRun(closeRunId).orElseThrow(() -> ApiException.notFound("close run not found: " + closeRunId));
    }

    public List<CloseRun> list(LocalDate bizDate, Basis basis) {
        return dao.listRuns(bizDate, basis);
    }

    // ---- 도우미 ----

    private BusinessDay lockNowait(LocalDate d) {
        BusinessDay day;
        try {
            day = days.lockForUpdateNowait(d);
        } catch (PessimisticLockingFailureException e) {
            throw ApiException.conflict("CLOSE_ALREADY_RUNNING", "business day " + d + " is locked by another request");
        }
        if (day == null) {
            throw ApiException.notFound("business day not found: " + d);
        }
        return day;
    }

    static String status(BusinessDay day, Basis basis) {
        return basis == Basis.EXECUTION ? day.executionCloseStatus() : day.settlementCloseStatus();
    }

    private String logicVersion() {
        return "close-w3/" + properties.postingMode().name();
    }

}
