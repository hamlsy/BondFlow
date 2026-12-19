package dev.bondflow.app.close;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 잔고와 스냅샷 조회. 정렬 (portfolio_id, bond_id, basis). */
@RestController
public class LedgerController {

    private final CloseDao dao;
    private final ReconciliationService reconciliation;

    public LedgerController(CloseDao dao, ReconciliationService reconciliation) {
        this.dao = dao;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/api/reconciliation")
    public ReconciliationService.Result reconcile(@RequestParam LocalDate bizDate, @RequestParam Basis basis) {
        return reconciliation.reconcile(bizDate, basis);
    }

    @GetMapping("/api/positions")
    public List<PositionResponse> positions(@RequestParam(required = false) Basis basis,
                                            @RequestParam(required = false) Long portfolioId,
                                            @RequestParam(required = false) Long bondId) {
        StringBuilder sql = new StringBuilder("SELECT portfolio_id, bond_id, basis, quantity, book_amount, "
                + "avg_acquired_date FROM position WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (basis != null) {
            sql.append(" AND basis = ?");
            args.add(basis.name());
        }
        if (portfolioId != null) {
            sql.append(" AND portfolio_id = ?");
            args.add(portfolioId);
        }
        if (bondId != null) {
            sql.append(" AND bond_id = ?");
            args.add(bondId);
        }
        sql.append(" ORDER BY portfolio_id, bond_id, basis");
        return dao.jdbc().query(sql.toString(), (rs, i) -> new PositionResponse(rs.getLong(1), rs.getLong(2),
                Basis.valueOf(rs.getString(3)), rs.getLong(4), rs.getLong(5), CloseDao.toLocalDate(rs, "avg_acquired_date")),
                args.toArray());
    }

    @GetMapping("/api/snapshots")
    public List<SnapshotResponse> snapshots(@RequestParam LocalDate date,
                                            @RequestParam(required = false) Basis basis,
                                            @RequestParam(required = false) Long portfolioId) {
        StringBuilder sql = new StringBuilder("SELECT biz_date, portfolio_id, bond_id, basis, quantity, book_amount, "
                + "avg_acquired_date, accrued_interest, close_execution_id FROM position_day_snapshot WHERE biz_date = ?");
        List<Object> args = new ArrayList<>();
        args.add(Date.valueOf(date));
        if (basis != null) {
            sql.append(" AND basis = ?");
            args.add(basis.name());
        }
        if (portfolioId != null) {
            sql.append(" AND portfolio_id = ?");
            args.add(portfolioId);
        }
        sql.append(" ORDER BY portfolio_id, bond_id, basis");
        return dao.jdbc().query(sql.toString(), (rs, i) -> new SnapshotResponse(rs.getDate(1).toLocalDate(),
                rs.getLong(2), rs.getLong(3), Basis.valueOf(rs.getString(4)), rs.getLong(5), rs.getLong(6),
                CloseDao.toLocalDate(rs, "avg_acquired_date"), rs.getLong(8), rs.getLong(9)), args.toArray());
    }

    public record PositionResponse(long portfolioId, long bondId, Basis basis, long quantity, long bookAmount,
                                   LocalDate avgAcquiredDate) {
    }

    public record SnapshotResponse(LocalDate bizDate, long portfolioId, long bondId, Basis basis, long quantity,
                                   long bookAmount, LocalDate avgAcquiredDate, long accruedInterest, long closeRunId) {
    }
}
