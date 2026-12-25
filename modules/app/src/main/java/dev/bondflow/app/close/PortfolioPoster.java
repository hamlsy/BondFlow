package dev.bondflow.app.close;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 반영 대상을 포트폴리오 단위로 나눠 반영한다(직접 작성: 포트폴리오 격리의 트랜잭션 경계).
 *
 * <p>포트폴리오마다 NESTED 트랜잭션(세이브포인트)을 쓴다. 한 포트폴리오에서 예외가 나면 그 세이브포인트까지만
 * 되돌리고, 그 포트폴리오를 FAILED로 기록한 뒤 다음 포트폴리오로 넘어간다. 바깥 트랜잭션(청크 또는 Tasklet)은
 * 다른 포트폴리오의 반영을 그대로 커밋한다. FAILED 기록은 REQUIRES_NEW로 바로 커밋한다.
 */
@Component
public class PortfolioPoster {

    private static final Logger log = LoggerFactory.getLogger(PortfolioPoster.class);

    private final PostingService posting;
    private final PostingFaultInjector faults;
    private final CloseDao dao;
    private final TransactionTemplate nested;
    private final TransactionTemplate requiresNew;

    public PortfolioPoster(PostingService posting, PostingFaultInjector faults, CloseDao dao,
                           PlatformTransactionManager txManager) {
        this.posting = posting;
        this.faults = faults;
        this.dao = dao;
        this.nested = new TransactionTemplate(txManager);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.requiresNew = new TransactionTemplate(txManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * items는 결정적 정렬 순이어야 한다. failed에 든 포트폴리오는 건너뛰고, 새로 실패한 포트폴리오를 failed에 더한다.
     *
     * @return 반영한 거래 수
     */
    public int postAll(List<? extends TradeToPost> items, Basis basis, long closeRunId, LocalDate bizDate,
                       Set<Long> failed) {
        int posted = 0;
        int i = 0;
        while (i < items.size()) {
            long portfolioId = items.get(i).portfolioId();
            List<TradeToPost> group = new ArrayList<>();
            while (i < items.size() && items.get(i).portfolioId() == portfolioId) {
                group.add(items.get(i++));
            }
            if (failed.contains(portfolioId)) {
                continue;
            }
            boolean ok = isolated(portfolioId, basis, closeRunId, failed, () -> {
                for (TradeToPost t : group) {
                    faults.beforePost(basis.name(), t.portfolioId(), t.tradeId());
                    posting.post(t, basis, closeRunId, bizDate);
                }
            });
            if (ok) {
                posted += group.size();
            }
        }
        return posted;
    }

    /**
     * 포트폴리오 하나의 반영을 세이브포인트 안에서 실행한다. 예외가 나면 그 포트폴리오만 되돌려 FAILED로 기록하고
     * failed에 더한다.
     *
     * @return 반영에 성공했는지
     */
    boolean isolated(long portfolioId, Basis basis, long closeRunId, Set<Long> failed, Runnable work) {
        try {
            nested.executeWithoutResult(status -> work.run());
            return true;
        } catch (RuntimeException e) {
            log.warn("close {} {}: portfolio {} failed: {}", closeRunId, basis, portfolioId, e.toString());
            failed.add(portfolioId);
            String reason = "POSTING_FAILED: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " " + e.getMessage());
            requiresNew.executeWithoutResult(status ->
                    dao.insertPortfolioResult(closeRunId, portfolioId, "FAILED", reason, 0, 0, null));
            return false;
        }
    }
}
