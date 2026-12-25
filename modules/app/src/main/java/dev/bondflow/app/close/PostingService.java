package dev.bondflow.app.close;

import static dev.bondflow.app.config.DbTime.NOW;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import dev.bondflow.domain.AcquiredDate;
import dev.bondflow.domain.Holding;
import dev.bondflow.domain.HoldingInterest;
import dev.bondflow.domain.MovingAverageCost;
import dev.bondflow.domain.PriceConversion;
import dev.bondflow.domain.SaleResult;

/**
 * 거래 한 건을 한 기준에 반영한다(직접 작성: 반영 순서와 잠금 순서).
 *
 * <p>호출한 트랜잭션 안에서 다음 순서로 쓴다: POSITION 행 잠금(FOR UPDATE) → TRADE_POSTING INSERT →
 * POSITION MERGE → BOND_HOLDING_SUMMARY MERGE. 같은 거래가 두 번 ACTIVE로 반영되면
 * ux_trade_posting_active가 막는다(DuplicateKeyException).
 */
@Component
public class PostingService {

    private final JdbcTemplate jdbc;

    public PostingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void post(TradeToPost t, Basis basis, long closeRunId, LocalDate bizDate) {
        List<Object[]> rows = jdbc.query("SELECT quantity, book_amount, avg_acquired_date FROM position "
                + "WHERE portfolio_id = ? AND bond_id = ? AND basis = ? FOR UPDATE",
                (rs, i) -> new Object[] {rs.getLong(1), rs.getLong(2), rs.getDate(3)},
                t.portfolioId(), t.bondId(), basis.name());
        long qty = rows.isEmpty() ? 0 : (long) rows.get(0)[0];
        long book = rows.isEmpty() ? 0 : (long) rows.get(0)[1];
        Date acquiredSql = rows.isEmpty() ? null : (Date) rows.get(0)[2];
        LocalDate acquired = acquiredSql == null ? null : acquiredSql.toLocalDate();

        Holding before = new Holding(qty, book);
        LocalDate basisDate = basis == Basis.EXECUTION ? t.tradeDate() : t.settlementDate();
        long clean = PriceConversion.cleanAmount(t.quantity(), t.cleanPrice(), t.faceUnit());

        Holding after;
        LocalDate newAcquired;
        long quantityDelta;
        long amountDelta;
        Long realizedPnl;
        Long holdingInterest = null;
        if ("BUY".equals(t.side())) {
            after = MovingAverageCost.buy(before, t.quantity(), clean);
            newAcquired = AcquiredDate.afterBuy(acquired, qty, basisDate, t.quantity());
            quantityDelta = t.quantity();
            amountDelta = clean;
            realizedPnl = null;
        } else {
            SaleResult sale = MovingAverageCost.sell(before, t.quantity(), clean);
            after = sale.remaining();
            newAcquired = AcquiredDate.afterSell(acquired, after.quantity());
            quantityDelta = -t.quantity();
            amountDelta = -sale.bookReduction();
            realizedPnl = sale.realizedPnl();
            if (basis == Basis.SETTLEMENT) {
                holdingInterest = t.couponRate().signum() == 0 ? 0L
                        : HoldingInterest.of(t.quantity(), t.couponRate(), t.periodStart(), acquired, t.settlementDate());
            }
        }

        long postingId = jdbc.queryForObject("SELECT trade_posting_seq.NEXTVAL FROM dual", Long.class);
        jdbc.update("INSERT INTO trade_posting (posting_id, trade_id, basis, posting_kind, posting_status, biz_date, "
                + "close_execution_id, quantity_delta, amount_delta, realized_pnl, holding_interest, created_at) "
                + "VALUES (?, ?, ?, 'NORMAL', 'ACTIVE', ?, ?, ?, ?, ?, ?, " + NOW + ")",
                postingId, t.tradeId(), basis.name(), Date.valueOf(bizDate), closeRunId, quantityDelta, amountDelta,
                realizedPnl, holdingInterest);

        Date acquiredValue = newAcquired == null ? null : Date.valueOf(newAcquired);
        if (rows.isEmpty()) {
            jdbc.update("INSERT INTO position (portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date, "
                    + "last_posting_id, version, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 0, " + NOW + ")",
                    t.portfolioId(), t.bondId(), basis.name(), after.quantity(), after.bookAmount(), acquiredValue,
                    postingId);
        } else {
            jdbc.update("UPDATE position SET quantity = ?, book_amount = ?, avg_acquired_date = ?, last_posting_id = ?, "
                    + "version = version + 1, updated_at = " + NOW + " WHERE portfolio_id = ? AND bond_id = ? AND basis = ?",
                    after.quantity(), after.bookAmount(), acquiredValue, postingId, t.portfolioId(), t.bondId(),
                    basis.name());
        }

        jdbc.update("""
                MERGE INTO bond_holding_summary s
                USING (SELECT ? AS bond_id, ? AS basis, ? AS delta FROM dual) d
                ON (s.bond_id = d.bond_id AND s.basis = d.basis)
                WHEN MATCHED THEN UPDATE SET s.total_quantity = s.total_quantity + d.delta,
                                             s.version = s.version + 1, s.updated_at = %s
                WHEN NOT MATCHED THEN INSERT (bond_id, basis, total_quantity, version, updated_at)
                                      VALUES (d.bond_id, d.basis, d.delta, 0, %s)""".formatted(NOW, NOW),
                t.bondId(), basis.name(), quantityDelta);
    }
}
