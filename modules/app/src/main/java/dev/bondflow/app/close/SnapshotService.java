package dev.bondflow.app.close;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 업무일 스냅샷(J5, J6). 이 마감 실행에서 완료된 포트폴리오의 그 기준 POSITION 행 전부를 (D, basis)로 저장한다.
 * 경과이자는 D가 속한 이자기간의 ACT_ACT_ICMA이고, 할인채·수량 0·기간 없음은 0이다.
 */
@Component
public class SnapshotService {

    private final JdbcTemplate jdbc;
    private final PrecheckService precheck;

    public SnapshotService(JdbcTemplate jdbc, PrecheckService precheck) {
        this.jdbc = jdbc;
        this.precheck = precheck;
    }

    public int snapshot(CloseRun run, Set<Long> completedPortfolios) {
        if (completedPortfolios.isEmpty()) {
            return 0;
        }
        record Row(long portfolioId, long bondId, long quantity, long bookAmount, Date acquired, BigDecimal rate,
                   int frequency) {
        }
        List<Row> rows = jdbc.query("""
                SELECT p.portfolio_id, p.bond_id, p.quantity, p.book_amount, p.avg_acquired_date,
                       b.coupon_rate, b.coupon_frequency
                  FROM position p JOIN bond_instrument b ON b.bond_id = p.bond_id
                 WHERE p.basis = ?
                 ORDER BY p.portfolio_id, p.bond_id""",
                (rs, i) -> new Row(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getDate(5),
                        rs.getBigDecimal(6), rs.getInt(7)),
                run.basis().name());
        LocalDate d = run.bizDate();
        List<Object[]> batch = new ArrayList<>();
        for (Row r : rows) {
            if (!completedPortfolios.contains(r.portfolioId())) {
                continue;
            }
            Long accrued = r.quantity() == 0 ? 0L
                    : precheck.accrued(r.bondId(), r.quantity(), r.rate(), r.frequency(), d);
            batch.add(new Object[] {Date.valueOf(d), r.portfolioId(), r.bondId(), run.basis().name(), r.quantity(),
                    r.bookAmount(), r.acquired(), accrued == null ? 0L : accrued, run.closeRunId()});
        }
        // 재시작으로 이 단계가 다시 돌 때를 위해 같은 포트폴리오의 그날 스냅샷을 먼저 지운다
        for (Long pid : completedPortfolios) {
            jdbc.update("DELETE FROM position_day_snapshot WHERE biz_date = ? AND basis = ? AND portfolio_id = ?",
                    Date.valueOf(d), run.basis().name(), pid);
        }
        jdbc.batchUpdate("INSERT INTO position_day_snapshot (biz_date, portfolio_id, bond_id, basis, quantity, "
                + "book_amount, avg_acquired_date, accrued_interest, close_execution_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                batch);
        return batch.size();
    }
}
