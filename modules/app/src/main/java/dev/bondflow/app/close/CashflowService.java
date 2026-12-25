package dev.bondflow.app.close;

import static dev.bondflow.app.config.DbTime.NOW;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import dev.bondflow.domain.CouponAmount;
import dev.bondflow.domain.Holding;
import dev.bondflow.domain.MovingAverageCost;
import dev.bondflow.domain.SaleResult;

/**
 * 이표 지급과 만기 상환 반영(B5, B6, K1, K4). 직접 작성: 멱등 반영과 잠금 순서.
 *
 * <p>대상은 payment_date = 업무일인 이표 일정이다. 이미 ACTIVE 반영이 있는 현금흐름은 읽지 않으므로 재시작·부분 재마감은
 * 남은 것만 반영하고, 최종 방어선은 ux_cashflow_posting_active다. 상환의 쓰기 순서는 거래 반영과 같다:
 * POSITION 잠금 → 반영 행 → POSITION → BOND_HOLDING_SUMMARY.
 */
@Component
public class CashflowService {

    private static final String NOT_POSTED = """
             AND NOT EXISTS (SELECT 1 FROM cashflow_posting c
                              WHERE c.portfolio_id = h.portfolio_id AND c.bond_id = h.bond_id
                                AND c.coupon_seq = s.coupon_seq AND c.event_type = '%s' AND c.basis = h.basis
                                AND c.posting_status = 'ACTIVE')
            """;

    private final JdbcTemplate jdbc;
    private final CloseDao dao;
    private final PortfolioPoster poster;
    private final PostingFaultInjector faults;

    public CashflowService(JdbcTemplate jdbc, CloseDao dao, PortfolioPoster poster, PostingFaultInjector faults) {
        this.jdbc = jdbc;
        this.dao = dao;
        this.poster = poster;
        this.faults = faults;
    }

    private record Coupon(long portfolioId, long bondId, int couponSeq, long baseQuantity, BigDecimal rate,
                          int frequency) {
    }

    private record Redemption(long portfolioId, long bondId, int couponSeq) {
    }

    /**
     * 이 마감 실행 대상 포트폴리오의 현금흐름을 반영한다. 결제 기준은 이표와 상환, 체결 기준은 상환만.
     * 포트폴리오마다 세이브포인트로 격리한다(J6).
     *
     * @return 반영한 현금흐름 수
     */
    public int post(CloseRun run, List<Long> scope) {
        Set<Long> targets = new HashSet<>(scope);
        Set<Long> failed = dao.resultPortfolios(run.closeRunId());
        Map<Long, List<Runnable>> work = new TreeMap<>();
        if (run.basis() == Basis.SETTLEMENT) {
            for (Coupon c : dueCoupons(run)) {
                if (targets.contains(c.portfolioId())) {
                    work.computeIfAbsent(c.portfolioId(), k -> new ArrayList<>()).add(() -> postCoupon(c, run));
                }
            }
        }
        for (Redemption r : dueRedemptions(run)) {
            if (targets.contains(r.portfolioId())) {
                work.computeIfAbsent(r.portfolioId(), k -> new ArrayList<>()).add(() -> postRedemption(r, run));
            }
        }
        int posted = 0;
        for (Map.Entry<Long, List<Runnable>> e : work.entrySet()) {
            if (failed.contains(e.getKey())) {
                continue;
            }
            if (poster.isolated(e.getKey(), run.basis(), run.closeRunId(), failed,
                    () -> e.getValue().forEach(Runnable::run))) {
                posted += e.getValue().size();
            }
        }
        return posted;
    }

    /** 기준 수량은 직전 영업일 결제 기준 스냅샷의 수량이다(B6). 첫 영업일에는 스냅샷이 없으므로 이표도 없다. */
    private List<Coupon> dueCoupons(CloseRun run) {
        LocalDate previous = dao.previousBusinessDay(run.bizDate());
        if (previous == null) {
            return List.of();
        }
        return jdbc.query("""
                SELECT h.portfolio_id, h.bond_id, s.coupon_seq, h.quantity, s.coupon_rate, b.coupon_frequency
                  FROM bond_coupon_schedule s
                  JOIN bond_instrument b ON b.bond_id = s.bond_id
                  JOIN position_day_snapshot h ON h.bond_id = s.bond_id
                 WHERE s.payment_date = ? AND b.coupon_frequency > 0
                   AND h.biz_date = ? AND h.basis = 'SETTLEMENT' AND h.quantity > 0
                """ + NOT_POSTED.formatted("COUPON") + " ORDER BY h.portfolio_id, h.bond_id, s.coupon_seq",
                (rs, i) -> new Coupon(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getLong(4), rs.getBigDecimal(5),
                        rs.getInt(6)),
                Date.valueOf(run.bizDate()), Date.valueOf(previous));
    }

    private List<Redemption> dueRedemptions(CloseRun run) {
        return jdbc.query("""
                SELECT h.portfolio_id, h.bond_id, s.coupon_seq
                  FROM bond_coupon_schedule s
                  JOIN position h ON h.bond_id = s.bond_id
                 WHERE s.payment_date = ? AND s.is_final = 'Y' AND h.basis = ? AND h.quantity > 0
                """ + NOT_POSTED.formatted("REDEMPTION") + " ORDER BY h.portfolio_id, h.bond_id",
                (rs, i) -> new Redemption(rs.getLong(1), rs.getLong(2), rs.getInt(3)),
                Date.valueOf(run.bizDate()), run.basis().name());
    }

    private void postCoupon(Coupon c, CloseRun run) {
        faults.beforeCashflow(run.basis().name(), c.portfolioId(), c.bondId());
        long amount = CouponAmount.of(c.baseQuantity(), c.rate(), c.frequency());
        insert(c.portfolioId(), c.bondId(), c.couponSeq(), "COUPON", run, c.baseQuantity(), amount, 0, 0, 0, null);
    }

    private void postRedemption(Redemption r, CloseRun run) {
        String basis = run.basis().name();
        faults.beforeCashflow(basis, r.portfolioId(), r.bondId());
        Holding before = jdbc.queryForObject("SELECT quantity, book_amount FROM position "
                + "WHERE portfolio_id = ? AND bond_id = ? AND basis = ? FOR UPDATE",
                (rs, i) -> new Holding(rs.getLong(1), rs.getLong(2)), r.portfolioId(), r.bondId(), basis);
        // 상환은 액면 100%에 전량을 파는 것과 같다. 장부금액 전액이 빠지고 손익 = 원금 − 장부금액
        long principal = before.quantity();
        SaleResult result = MovingAverageCost.sell(before, before.quantity(), principal);
        insert(r.portfolioId(), r.bondId(), r.couponSeq(), "REDEMPTION", run, before.quantity(), 0, principal,
                -before.quantity(), -result.bookReduction(), result.realizedPnl());
        jdbc.update("UPDATE position SET quantity = 0, book_amount = 0, avg_acquired_date = NULL, "
                + "version = version + 1, updated_at = " + NOW + " WHERE portfolio_id = ? AND bond_id = ? AND basis = ?",
                r.portfolioId(), r.bondId(), basis);
        int updated = jdbc.update("UPDATE bond_holding_summary SET total_quantity = total_quantity - ?, "
                + "version = version + 1, updated_at = " + NOW + " WHERE bond_id = ? AND basis = ?",
                before.quantity(), r.bondId(), basis);
        if (updated != 1) {
            throw new IllegalStateException("bond_holding_summary row missing: bond " + r.bondId() + " " + basis);
        }
    }

    private void insert(long portfolioId, long bondId, int couponSeq, String eventType, CloseRun run, long baseQuantity,
                        long couponAmount, long principal, long quantityDelta, long bookDelta, Long realizedPnl) {
        jdbc.update("INSERT INTO cashflow_posting (cashflow_posting_id, portfolio_id, bond_id, coupon_seq, event_type, "
                + "basis, payment_date, base_quantity, coupon_amount, principal_amount, quantity_delta, "
                + "book_amount_delta, realized_pnl, posting_status, close_execution_id, created_at) "
                + "VALUES (cashflow_posting_seq.NEXTVAL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, " + NOW + ")",
                portfolioId, bondId, couponSeq, eventType, run.basis().name(), Date.valueOf(run.bizDate()), baseQuantity,
                couponAmount, principal, quantityDelta, bookDelta, realizedPnl, run.closeRunId());
    }
}
