package dev.bondflow.app.close;

import static dev.bondflow.app.config.DbTime.NOW;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 마감 실행·결과·업무일 상태의 JDBC 접근. 트랜잭션은 호출하는 쪽이 정한다. */
@Repository
public class CloseDao {

    private static final String RUN_COLUMNS = """
            close_execution_id, biz_date, basis, job_execution_id, close_scope, status, requested_by,
            started_at, ended_at, processed_count, held_portfolio_count, state_hash, logic_version, failure_reason""";

    static final RowMapper<CloseRun> RUN_MAPPER = (rs, i) -> new CloseRun(
            rs.getLong("close_execution_id"),
            rs.getDate("biz_date").toLocalDate(),
            Basis.valueOf(rs.getString("basis")),
            (Long) rs.getObject("job_execution_id", Long.class),
            rs.getString("close_scope"),
            rs.getString("status"),
            rs.getString("requested_by"),
            toLocal(rs.getTimestamp("started_at")),
            toLocal(rs.getTimestamp("ended_at")),
            rs.getLong("processed_count"),
            rs.getInt("held_portfolio_count"),
            rs.getString("state_hash"),
            rs.getString("logic_version"),
            rs.getString("failure_reason"));

    private final JdbcTemplate jdbc;

    public CloseDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    // ---- close_execution ----

    public long insertRun(LocalDate bizDate, Basis basis, String scope, String requestedBy, String logicVersion) {
        long id = jdbc.queryForObject("SELECT close_execution_seq.NEXTVAL FROM dual", Long.class);
        jdbc.update("INSERT INTO close_execution (close_execution_id, biz_date, basis, close_scope, status, requested_by, "
                + "started_at, logic_version) VALUES (?, ?, ?, ?, 'RUNNING', ?, " + NOW + ", ?)",
                id, Date.valueOf(bizDate), basis.name(), scope, requestedBy, logicVersion);
        return id;
    }

    public Optional<CloseRun> findRun(long closeRunId) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM close_execution WHERE close_execution_id = ?",
                RUN_MAPPER, closeRunId).stream().findFirst();
    }

    public List<CloseRun> listRuns(LocalDate bizDate, Basis basis) {
        StringBuilder sql = new StringBuilder("SELECT " + RUN_COLUMNS + " FROM close_execution WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (bizDate != null) {
            sql.append(" AND biz_date = ?");
            args.add(Date.valueOf(bizDate));
        }
        if (basis != null) {
            sql.append(" AND basis = ?");
            args.add(basis.name());
        }
        sql.append(" ORDER BY close_execution_id DESC");
        return jdbc.query(sql.toString(), RUN_MAPPER, args.toArray());
    }

    /** 그날 그 기준의 가장 최근 마감 실행 ID. 없으면 null. */
    public Long latestRunId(LocalDate bizDate, Basis basis) {
        return jdbc.queryForObject("SELECT MAX(close_execution_id) FROM close_execution WHERE biz_date = ? AND basis = ?",
                Long.class, Date.valueOf(bizDate), basis.name());
    }

    public void setJobExecutionId(long closeRunId, long jobExecutionId) {
        jdbc.update("UPDATE close_execution SET job_execution_id = ? WHERE close_execution_id = ?",
                jobExecutionId, closeRunId);
    }

    public void markRunRunning(long closeRunId) {
        jdbc.update("UPDATE close_execution SET status = 'RUNNING', ended_at = NULL, failure_reason = NULL "
                + "WHERE close_execution_id = ?", closeRunId);
    }

    public void finishRun(long closeRunId, String status, long processedCount, int heldCount, String stateHash,
                          String failureReason) {
        jdbc.update("UPDATE close_execution SET status = ?, ended_at = " + NOW + ", processed_count = ?, "
                + "held_portfolio_count = ?, state_hash = ?, failure_reason = ? WHERE close_execution_id = ?",
                status, processedCount, heldCount, stateHash, failureReason, closeRunId);
    }

    // ---- business_day 상태 ----

    public void setDayStatus(LocalDate bizDate, Basis basis, String status) {
        jdbc.update("UPDATE business_day SET " + basis.statusColumn() + " = ?, updated_at = " + NOW
                + " WHERE biz_date = ?", status, Date.valueOf(bizDate));
    }

    public String dayStatus(LocalDate bizDate, Basis basis) {
        return jdbc.queryForObject("SELECT " + basis.statusColumn() + " FROM business_day WHERE biz_date = ?",
                String.class, Date.valueOf(bizDate));
    }

    /** 직전 영업일. 캘린더 첫 영업일이면 null. */
    public LocalDate previousBusinessDay(LocalDate bizDate) {
        Date d = jdbc.queryForObject("SELECT MAX(biz_date) FROM business_day WHERE biz_date < ? AND is_business_day = 'Y'",
                Date.class, Date.valueOf(bizDate));
        return d == null ? null : d.toLocalDate();
    }

    /** 그 기준으로 bizDate 뒤 날 중 NOT_STARTED가 아닌 날이 있는지(H3). */
    public boolean laterDayStarted(LocalDate bizDate, Basis basis) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM business_day WHERE biz_date > ? AND "
                + basis.statusColumn() + " <> 'NOT_STARTED'", Integer.class, Date.valueOf(bizDate));
        return n != null && n > 0;
    }

    // ---- close_portfolio_result ----

    /**
     * 그날 그 기준에서 아직 끝나지 않은(보류·실패) 포트폴리오.
     * 가장 최근 FULL 마감 실행 이후의 실행만 보고, 포트폴리오마다 가장 최근 결과로 판단한다(롤백 전 실행 제외).
     */
    public Set<Long> pendingPortfolios(LocalDate bizDate, Basis basis) {
        List<Long> ids = jdbc.queryForList("""
                SELECT portfolio_id FROM (
                    SELECT r.portfolio_id, r.status,
                           ROW_NUMBER() OVER (PARTITION BY r.portfolio_id ORDER BY r.close_execution_id DESC) rn
                      FROM close_portfolio_result r
                      JOIN close_execution e ON e.close_execution_id = r.close_execution_id
                     WHERE e.biz_date = ? AND e.basis = ?
                       AND e.close_execution_id >= (SELECT NVL(MAX(f.close_execution_id), 0) FROM close_execution f
                                                     WHERE f.biz_date = ? AND f.basis = ? AND f.close_scope = 'FULL'))
                 WHERE rn = 1 AND status IN ('HELD', 'FAILED')
                 ORDER BY portfolio_id""", Long.class,
                Date.valueOf(bizDate), basis.name(), Date.valueOf(bizDate), basis.name());
        return new LinkedHashSet<>(ids);
    }

    /** 이 마감 실행에서 이미 결과가 정해진 포트폴리오(보류·실패). */
    public Set<Long> resultPortfolios(long closeRunId) {
        return new LinkedHashSet<>(jdbc.queryForList(
                "SELECT portfolio_id FROM close_portfolio_result WHERE close_execution_id = ?", Long.class, closeRunId));
    }

    public void insertPortfolioResult(long closeRunId, long portfolioId, String status, String holdReason,
                                      int precheckErrorCount, long processedCount, String stateHash) {
        jdbc.update("INSERT INTO close_portfolio_result (close_execution_id, portfolio_id, status, hold_reason, "
                + "precheck_error_count, processed_count, state_hash, finished_at) VALUES (?, ?, ?, ?, ?, ?, ?, " + NOW + ")",
                closeRunId, portfolioId, status, truncate(holdReason, 200), precheckErrorCount, processedCount, stateHash);
    }

    public int countPendingResults(long closeRunId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM close_portfolio_result WHERE close_execution_id = ? "
                + "AND status IN ('HELD', 'FAILED')", Integer.class, closeRunId);
        return n == null ? 0 : n;
    }

    // ---- close_step ----

    public long insertStep(long closeRunId, String stepName) {
        long id = jdbc.queryForObject("SELECT close_step_seq.NEXTVAL FROM dual", Long.class);
        jdbc.update("INSERT INTO close_step (close_step_id, close_execution_id, step_name, status, last_heartbeat_at, "
                + "updated_at) VALUES (?, ?, ?, 'RUNNING', " + NOW + ", " + NOW + ")", id, closeRunId, stepName);
        return id;
    }

    public void heartbeat(long closeStepId, long processedCount, String lastCommitKey) {
        jdbc.update("UPDATE close_step SET processed_count = ?, last_commit_key = ?, last_heartbeat_at = " + NOW
                + ", updated_at = " + NOW + " WHERE close_step_id = ?", processedCount, truncate(lastCommitKey, 100),
                closeStepId);
    }

    public void finishStep(long closeStepId, String status, long processedCount) {
        jdbc.update("UPDATE close_step SET status = ?, processed_count = ?, last_heartbeat_at = " + NOW
                + ", updated_at = " + NOW + " WHERE close_step_id = ?", status, processedCount, closeStepId);
    }

    // ---- 반영 수 ----

    public long countPostings(long closeRunId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM trade_posting WHERE close_execution_id = ? "
                + "AND posting_status = 'ACTIVE'", Long.class, closeRunId);
        return n == null ? 0 : n;
    }

    public long countPostings(long closeRunId, long portfolioId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM trade_posting p JOIN trade_intake t ON t.trade_id = p.trade_id "
                + "WHERE p.close_execution_id = ? AND p.posting_status = 'ACTIVE' AND t.portfolio_id = ?",
                Long.class, closeRunId, portfolioId);
        return n == null ? 0 : n;
    }

    /** UTF-8 바이트 수로 자른다. VARCHAR2(n)의 길이 기준이 바이트일 때도 저장이 실패하지 않게 한다. */
    static String truncate(String value, int maxBytes) {
        if (value == null) {
            return null;
        }
        int bytes = 0;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            bytes += cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
            if (bytes > maxBytes) {
                return value.substring(0, i);
            }
            i += Character.charCount(cp);
        }
        return value;
    }

    static LocalDateTime toLocal(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    static LocalDate toLocalDate(ResultSet rs, String column) throws SQLException {
        Date d = rs.getDate(column);
        return d == null ? null : d.toLocalDate();
    }
}
