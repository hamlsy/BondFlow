package dev.bondflow.app.close;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import dev.bondflow.app.config.CloseProperties;
import dev.bondflow.domain.AccruedInterest;
import dev.bondflow.domain.PriceConversion;

/**
 * 마감 사전점검(B8, H1, I2, J6). 호출한 트랜잭션 안에서 오류를 기록하고 보류 포트폴리오 결과를 만든다.
 * 체결 마감은 거래의 경과이자와 결제금액도 채운다.
 */
@Component
public class PrecheckService {

    /** NUMBER(18,0)에 들어가는 가장 큰 금액. */
    private static final long MAX_AMOUNT = 999_999_999_999_999_999L;

    private final JdbcTemplate jdbc;
    private final CloseDao dao;
    private final CloseProperties properties;

    public PrecheckService(JdbcTemplate jdbc, CloseDao dao, CloseProperties properties) {
        this.jdbc = jdbc;
        this.dao = dao;
        this.properties = properties;
    }

    /** 사전점검 결과: 대상 포트폴리오(정렬)와 점검한 거래 수. */
    public record Result(List<Long> scopePortfolios, int checkedTrades) {
    }

    private record Trade(long tradeId, long portfolioId, long bondId, String side, LocalDate tradeDate,
                         LocalDate settlementDate, long quantity, BigDecimal cleanPrice, long faceUnit,
                         LocalDate maturityDate, BigDecimal couponRate, int couponFrequency,
                         boolean executionPosted) {
    }

    private record Error(long portfolioId, Long tradeId, String rule, String detail) {
    }

    public Result run(CloseRun run, List<Long> partialPortfolios) {
        LocalDate d = run.bizDate();
        Basis basis = run.basis();
        List<Long> scope = partialPortfolios != null ? new ArrayList<>(new TreeSet<>(partialPortfolios))
                : fullScope(d, basis);
        Set<Long> scopeSet = new LinkedHashSet<>(scope);

        List<Trade> trades = loadTrades(d, basis).stream().filter(t -> scopeSet.contains(t.portfolioId())).toList();
        List<Error> errors = new ArrayList<>();
        Map<Long, String> unpostable = new TreeMap<>();
        if (basis == Basis.EXECUTION) {
            for (Trade t : trades) {
                checkExecution(t, errors);
                String failure = fillAmounts(t);
                if (failure != null) {
                    unpostable.putIfAbsent(t.portfolioId(), failure + ": trade " + t.tradeId());
                }
            }
            checkAvailable(d, trades, errors);
        } else {
            for (Trade t : trades) {
                Integer posted = jdbc.queryForObject("SELECT COUNT(*) FROM trade_posting WHERE trade_id = ? "
                        + "AND basis = 'EXECUTION' AND posting_status = 'ACTIVE'", Integer.class, t.tradeId());
                if (posted == null || posted == 0) {
                    errors.add(new Error(t.portfolioId(), t.tradeId(), "EXECUTION_NOT_POSTED",
                            "no active execution posting"));
                }
            }
        }

        Map<Long, List<Error>> byPortfolio = new LinkedHashMap<>();
        for (Error e : errors) {
            jdbc.update("INSERT INTO precheck_error (precheck_error_id, close_execution_id, portfolio_id, trade_id, "
                    + "rule_name, detail, detected_at) VALUES (precheck_error_seq.NEXTVAL, ?, ?, ?, ?, ?, "
                    + dev.bondflow.app.config.DbTime.NOW + ")",
                    run.closeRunId(), e.portfolioId(), e.tradeId(), e.rule(), CloseDao.truncate(e.detail(), 500));
            byPortfolio.computeIfAbsent(e.portfolioId(), k -> new ArrayList<>()).add(e);
        }
        new TreeSet<>(byPortfolio.keySet()).forEach(pid -> {
            List<Error> list = byPortfolio.get(pid);
            String reason = String.join(",", new TreeSet<>(list.stream().map(Error::rule).toList()));
            dao.insertPortfolioResult(run.closeRunId(), pid, "HELD", reason, list.size(), 0, null);
        });
        // 금액을 계산하거나 저장할 수 없는 거래가 있으면 그 포트폴리오만 실패시킨다(K6, K7). 규칙 위반으로 이미 보류된 포트폴리오는 HELD로 둔다
        unpostable.forEach((pid, reason) -> {
            if (!byPortfolio.containsKey(pid)) {
                dao.insertPortfolioResult(run.closeRunId(), pid, "FAILED", reason, 0, 0, null);
            }
        });
        return new Result(scope, trades.size());
    }

    /** FULL 대상: 그날 그 기준의 ACTIVE 거래가 있거나 그 기준 POSITION이 있는 포트폴리오. */
    private List<Long> fullScope(LocalDate d, Basis basis) {
        return jdbc.queryForList("SELECT portfolio_id FROM trade_intake WHERE status = 'ACTIVE' AND "
                + basis.tradeDateColumn() + " = ? UNION SELECT portfolio_id FROM position WHERE basis = ? "
                + "ORDER BY 1", Long.class, Date.valueOf(d), basis.name());
    }

    private List<Trade> loadTrades(LocalDate d, Basis basis) {
        return jdbc.query("""
                SELECT t.trade_id, t.portfolio_id, t.bond_id, t.side, t.trade_date, t.settlement_date, t.quantity,
                       t.clean_price, b.face_unit, b.maturity_date, b.coupon_rate, b.coupon_frequency,
                       CASE WHEN EXISTS (SELECT 1 FROM trade_posting p WHERE p.trade_id = t.trade_id
                                            AND p.basis = 'EXECUTION' AND p.posting_status = 'ACTIVE')
                            THEN 1 ELSE 0 END AS execution_posted
                  FROM trade_intake t JOIN bond_instrument b ON b.bond_id = t.bond_id
                 WHERE t.status = 'ACTIVE' AND t.%s = ?
                 ORDER BY t.portfolio_id, t.bond_id, t.trade_date, t.trade_ref""".formatted(basis.tradeDateColumn()),
                (rs, i) -> new Trade(rs.getLong("trade_id"), rs.getLong("portfolio_id"), rs.getLong("bond_id"),
                        rs.getString("side"), rs.getDate("trade_date").toLocalDate(),
                        rs.getDate("settlement_date").toLocalDate(), rs.getLong("quantity"),
                        rs.getBigDecimal("clean_price"), rs.getLong("face_unit"),
                        rs.getDate("maturity_date").toLocalDate(), rs.getBigDecimal("coupon_rate"),
                        rs.getInt("coupon_frequency"), rs.getInt("execution_posted") == 1),
                Date.valueOf(d));
    }

    private void checkExecution(Trade t, List<Error> errors) {
        if (t.settlementDate().isBefore(t.tradeDate())) {
            errors.add(new Error(t.portfolioId(), t.tradeId(), "SETTLEMENT_BEFORE_TRADE",
                    "settlement " + t.settlementDate() + " before trade " + t.tradeDate()));
        }
        BigDecimal max = BigDecimal.valueOf(t.faceUnit()).multiply(properties.priceMaxMultiple());
        if (t.cleanPrice().signum() <= 0 || t.cleanPrice().compareTo(max) > 0) {
            errors.add(new Error(t.portfolioId(), t.tradeId(), "PRICE_OUT_OF_RANGE",
                    "price " + t.cleanPrice().toPlainString() + " not in (0, " + max.toPlainString() + "]"));
        }
        if (!t.tradeDate().isBefore(t.maturityDate())) {
            errors.add(new Error(t.portfolioId(), t.tradeId(), "BOND_MATURED",
                    "trade date " + t.tradeDate() + " on or after maturity " + t.maturityDate()));
        } else if (!t.settlementDate().isBefore(t.maturityDate())) {
            // K2: 결제일이 만기일 이후면 속한 이자기간이 없다
            errors.add(new Error(t.portfolioId(), t.tradeId(), "BOND_MATURED",
                    "settlement date " + t.settlementDate() + " on or after maturity " + t.maturityDate()));
        }
    }

    /**
     * 경과이자 = 결제일이 속한 이자기간(period_start ≤ 결제일 < period_end)의 ACT_ACT_ICMA. 할인채는 0.
     *
     * @return 반영할 수 없는 거래면 사유(AMOUNT_OVERFLOW, COUPON_PERIOD_MISSING), 정상이면 null
     */
    private String fillAmounts(Trade t) {
        if (t.cleanPrice().signum() <= 0) {
            return null; // PRICE_OUT_OF_RANGE로 보류된다
        }
        long clean;
        Long accrued;
        try {
            clean = PriceConversion.cleanAmount(t.quantity(), t.cleanPrice(), t.faceUnit());
            accrued = accrued(t.bondId(), t.quantity(), t.couponRate(), t.couponFrequency(), t.settlementDate());
            if (clean > MAX_AMOUNT || (accrued != null && Math.addExact(clean, accrued) > MAX_AMOUNT)) {
                return "AMOUNT_OVERFLOW";
            }
        } catch (ArithmeticException e) {
            return "AMOUNT_OVERFLOW";
        }
        jdbc.update("UPDATE trade_intake SET accrued_interest = ?, settlement_amount = ? WHERE trade_id = ?",
                accrued, accrued == null ? null : clean + accrued, t.tradeId());
        return accrued == null ? "COUPON_PERIOD_MISSING" : null;
    }

    /** 기간을 못 찾으면 null(할인채는 0). */
    Long accrued(long bondId, long quantity, BigDecimal rate, int frequency, LocalDate date) {
        if (frequency == 0 || quantity == 0) {
            return 0L;
        }
        List<LocalDate[]> periods = jdbc.query("SELECT period_start, period_end FROM bond_coupon_schedule "
                + "WHERE bond_id = ? AND period_start <= ? AND period_end > ? ORDER BY coupon_seq",
                (rs, i) -> new LocalDate[] {rs.getDate(1).toLocalDate(), rs.getDate(2).toLocalDate()},
                bondId, Date.valueOf(date), Date.valueOf(date));
        if (periods.isEmpty()) {
            return null;
        }
        return AccruedInterest.actActIcma(quantity, rate, frequency, periods.get(0)[0], periods.get(0)[1], date);
    }

    private static boolean isToday(List<Trade> sells, long tradeId) {
        return sells.stream().anyMatch(s -> s.tradeId() == tradeId);
    }

    /**
     * SELL_EXCEEDS_AVAILABLE(I2, J7). 포트폴리오·채권마다 결제 기준 잔고에 결제 미반영 ACTIVE 거래를 결정적 정렬 순으로 더해,
     * 그날 매도마다 그 매도 결제일 이후의 모든 미결제 결제일 t에서
     * 예상 결제잔고(t) = 결제 기준 잔고 + Σ(매수, 결제일 ≤ t) − Σ(정렬상 앞선 매도와 이번 매도, 결제일 ≤ t) ≥ 0인지 본다.
     */
    private void checkAvailable(LocalDate d, List<Trade> todays, List<Error> errors) {
        Map<String, List<Trade>> sellsByKey = new LinkedHashMap<>();
        for (Trade t : todays) {
            if ("SELL".equals(t.side())) {
                sellsByKey.computeIfAbsent(t.portfolioId() + ":" + t.bondId(), k -> new ArrayList<>()).add(t);
            }
        }
        for (List<Trade> sells : sellsByKey.values()) {
            long portfolioId = sells.get(0).portfolioId();
            long bondId = sells.get(0).bondId();
            // 결제 미반영 ACTIVE 거래(어제 이전 T+1 포함), 결정적 정렬 순. 결제 마감이 동시에 돌아도 어긋나지 않게
            // 결제 기준 잔고를 같은 문장에서 읽는다(문장 단위 읽기 일관성, K6)
            record Pending(long tradeId, String side, LocalDate settle, long qty, long settledQty) {
            }
            List<Pending> pending = jdbc.query("""
                    SELECT t.trade_id, t.side, t.settlement_date, t.quantity,
                           NVL((SELECT s.quantity FROM position s WHERE s.portfolio_id = t.portfolio_id
                                   AND s.bond_id = t.bond_id AND s.basis = 'SETTLEMENT'), 0)
                      FROM trade_intake t
                     WHERE t.portfolio_id = ? AND t.bond_id = ? AND t.status = 'ACTIVE' AND t.trade_date <= ?
                       AND NOT EXISTS (SELECT 1 FROM trade_posting p WHERE p.trade_id = t.trade_id
                                        AND p.basis = 'SETTLEMENT' AND p.posting_status = 'ACTIVE')
                     ORDER BY t.portfolio_id, t.bond_id, t.trade_date, t.trade_ref""",
                    (rs, i) -> new Pending(rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getLong(4),
                            rs.getLong(5)),
                    portfolioId, bondId, Date.valueOf(d));
            // 그날 매도는 아직 결제 반영 전이므로 pending은 비지 않는다
            long settled = pending.isEmpty() ? 0 : pending.get(0).settledQty();
            TreeSet<LocalDate> dates = new TreeSet<>();
            pending.forEach(p -> dates.add(p.settle()));
            Set<Long> flagged = new LinkedHashSet<>();
            // J7: 반영 순서 점검. 정렬 순서대로 반영할 때 체결 기준 잔고 또는 결제일별 결제 기준 잔고가
            // 한 번이라도 음수가 되면 그 매도를 보류한다(같은 날 메꾸는 매수가 정렬상 뒤에 있는 경우).
            Long executed = jdbc.query("SELECT quantity FROM position WHERE portfolio_id = ? AND bond_id = ? "
                    + "AND basis = 'EXECUTION'", rs -> rs.next() ? rs.getLong(1) : 0L, portfolioId, bondId);
            long running = executed == null ? 0 : executed;
            for (Trade t : todays) {
                // 이미 체결 반영된 거래(앞 청크에서 커밋된 뒤 포트폴리오가 실패한 경우)는 체결 잔고에 들어 있다
                if (t.portfolioId() != portfolioId || t.bondId() != bondId || t.executionPosted()) {
                    continue;
                }
                running += "BUY".equals(t.side()) ? t.quantity() : -t.quantity();
                if (running < 0 && "SELL".equals(t.side()) && flagged.add(t.tradeId())) {
                    errors.add(new Error(portfolioId, t.tradeId(), "SELL_EXCEEDS_AVAILABLE",
                            "execution quantity would be " + running + " in posting order"));
                }
            }
            long settledRunning = settled;
            for (LocalDate t : dates) {
                for (Pending p : pending) {
                    if (!p.settle().equals(t)) {
                        continue;
                    }
                    settledRunning += "BUY".equals(p.side()) ? p.qty() : -p.qty();
                    if (settledRunning < 0 && "SELL".equals(p.side()) && isToday(sells, p.tradeId())
                            && flagged.add(p.tradeId())) {
                        errors.add(new Error(portfolioId, p.tradeId(), "SELL_EXCEEDS_AVAILABLE",
                                "settled quantity would be " + settledRunning + " on " + t + " in posting order"));
                    }
                }
            }
            for (Trade sell : sells) {
                if (flagged.contains(sell.tradeId())) {
                    continue;
                }
                int index = -1;
                for (int i = 0; i < pending.size(); i++) {
                    if (pending.get(i).tradeId() == sell.tradeId()) {
                        index = i;
                        break;
                    }
                }
                for (LocalDate t : dates.tailSet(sell.settlementDate(), true)) {
                    long projected = settled;
                    for (int i = 0; i < pending.size(); i++) {
                        Pending p = pending.get(i);
                        if (p.settle().isAfter(t)) {
                            continue;
                        }
                        if ("BUY".equals(p.side())) {
                            projected += p.qty();
                        } else if (i <= index) {
                            projected -= p.qty();
                        }
                    }
                    if (projected < 0) {
                        flagged.add(sell.tradeId());
                        errors.add(new Error(portfolioId, sell.tradeId(), "SELL_EXCEEDS_AVAILABLE",
                                "projected settled quantity " + projected + " on " + t));
                        break;
                    }
                }
            }
        }
    }
}
