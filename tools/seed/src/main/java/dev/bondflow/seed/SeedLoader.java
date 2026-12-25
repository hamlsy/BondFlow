package dev.bondflow.seed;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import javax.sql.DataSource;

/**
 * JDBC 배치 적재(B14). 빈 스키마에만 넣고 기존 데이터를 지우지 않는다. 거래는 50,000건마다 커밋하며,
 * 끝까지 성공했을 때만 감사 1행(action SEED)을 남긴다. 중간에 실패하면 빈 스키마에서 다시 시작한다.
 */
public final class SeedLoader {

    private static final int BATCH = 1_000;
    private static final int COMMIT_EVERY = 50_000;
    private static final String NOW = "CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS TIMESTAMP)";

    private final DataSource dataSource;

    public SeedLoader(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public void load(SeedData data, String commitHash) {
        try (Connection con = dataSource.getConnection()) {
            boolean autoCommit = con.getAutoCommit();
            con.setAutoCommit(false);
            try {
                requireEmpty(con);
                requireSameCalendar(con, data);
                Map<String, Long> portfolios = insertPortfolios(con, data.config().portfolios());
                Map<String, Long> bonds = insertBonds(con, data.bonds());
                insertTrades(con, data, portfolios, bonds);
                insertAudit(con, data, commitHash);
                con.commit();
                gatherStatistics(con);
            } catch (SQLException | RuntimeException e) {
                con.rollback();
                throw e;
            } finally {
                con.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("seed load failed: " + e.getMessage(), e);
        }
    }

    private static void requireEmpty(Connection con) throws SQLException {
        for (String table : List.of("portfolio", "bond_instrument", "trade_intake")) {
            try (Statement st = con.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE ROWNUM = 1")) {
                rs.next();
                if (rs.getInt(1) > 0) {
                    throw new IllegalStateException("schema is not empty (" + table + "); load into an empty schema");
                }
            }
        }
    }

    /** 생성기가 쓴 영업일과 DB의 영업일이 다르면 지급일에 마감이 없어 현금흐름이 빠진다. */
    private static void requireSameCalendar(Connection con, SeedData data) throws SQLException {
        Map<LocalDate, Boolean> calendar = new HashMap<>();
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery("SELECT biz_date, is_business_day FROM business_day")) {
            while (rs.next()) {
                calendar.put(rs.getDate(1).toLocalDate(), "Y".equals(rs.getString(2)));
            }
        }
        if (calendar.isEmpty()) {
            throw new IllegalStateException("business_day is empty; start the app once to create the calendar");
        }
        LocalDate first = data.days().get(0);
        LocalDate last = data.days().get(data.days().size() - 1);
        for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) {
            requireDay(calendar, d, data.days().contains(d));
        }
        TreeSet<LocalDate> dates = new TreeSet<>();
        data.trades().forEach(t -> dates.add(t.settlementDate()));
        data.bonds().forEach(b -> b.coupons().forEach(c -> dates.add(c.paymentDate())));
        for (LocalDate d : dates) {
            requireDay(calendar, d, true);
        }
    }

    private static void requireDay(Map<LocalDate, Boolean> calendar, LocalDate date, boolean businessDay) {
        if (!Boolean.valueOf(businessDay).equals(calendar.get(date))) {
            throw new IllegalStateException("business_day differs from the generator calendar at " + date);
        }
    }

    private static Map<String, Long> insertPortfolios(Connection con, int count) throws SQLException {
        long participantId;
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery("SELECT participant_seq.NEXTVAL FROM dual")) {
            rs.next();
            participantId = rs.getLong(1);
        }
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO participant (participant_id, participant_name, "
                + "participant_type, created_at) VALUES (?, '합성 참가자', 'ASSET_MANAGER', " + NOW + ")")) {
            ps.setLong(1, participantId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO portfolio (portfolio_id, participant_id, "
                + "portfolio_code, portfolio_name, status, created_at) VALUES (portfolio_seq.NEXTVAL, ?, ?, ?, "
                + "'ACTIVE', " + NOW + ")")) {
            for (int no = 1; no <= count; no++) {
                ps.setLong(1, participantId);
                ps.setString(2, portfolioCode(no));
                ps.setString(3, "합성 포트폴리오 " + no);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        return ids(con, "SELECT portfolio_code, portfolio_id FROM portfolio");
    }

    private static String portfolioCode(int no) {
        return "SP-%04d".formatted(no);
    }

    private static Map<String, Long> insertBonds(Connection con, List<SeedBond> bonds) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO bond_instrument (bond_id, bond_code, bond_name, "
                + "bond_type, issue_date, maturity_date, coupon_rate, coupon_frequency, face_unit, "
                + "day_count_convention, status) VALUES (bond_instrument_seq.NEXTVAL, ?, ?, ?, ?, ?, ?, ?, ?, "
                + "'ACT_ACT_ICMA', 'ACTIVE')")) {
            for (SeedBond b : bonds) {
                ps.setString(1, b.code());
                ps.setString(2, b.name());
                ps.setString(3, b.type());
                ps.setDate(4, Date.valueOf(b.issueDate()));
                ps.setDate(5, Date.valueOf(b.maturityDate()));
                ps.setBigDecimal(6, b.couponRate());
                ps.setInt(7, b.couponFrequency());
                ps.setLong(8, b.faceUnit());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        Map<String, Long> ids = ids(con, "SELECT bond_code, bond_id FROM bond_instrument");
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO bond_coupon_schedule (bond_id, coupon_seq, "
                + "period_start, period_end, payment_date, coupon_rate, is_final) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            for (SeedBond b : bonds) {
                for (SeedCoupon c : b.coupons()) {
                    ps.setLong(1, ids.get(b.code()));
                    ps.setInt(2, c.seq());
                    ps.setDate(3, Date.valueOf(c.periodStart()));
                    ps.setDate(4, Date.valueOf(c.periodEnd()));
                    ps.setDate(5, Date.valueOf(c.paymentDate()));
                    ps.setBigDecimal(6, c.rate());
                    ps.setString(7, c.isFinal() ? "Y" : "N");
                    ps.addBatch();
                }
            }
            ps.executeBatch();
        }
        return ids;
    }

    private static Map<String, Long> ids(Connection con, String sql) throws SQLException {
        Map<String, Long> ids = new HashMap<>();
        try (Statement st = con.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                ids.put(rs.getString(1), rs.getLong(2));
            }
        }
        return ids;
    }

    private static void insertTrades(Connection con, SeedData data, Map<String, Long> portfolios,
                                     Map<String, Long> bonds) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO trade_intake (trade_id, trade_ref, portfolio_id, "
                + "bond_id, side, trade_date, settlement_cycle, settlement_date, quantity, clean_price, status, "
                + "created_by, created_at) VALUES (trade_intake_seq.NEXTVAL, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', "
                + "'SEED', " + NOW + ")")) {
            int n = 0;
            for (SeedTrade t : data.trades()) {
                ps.setString(1, t.ref());
                ps.setLong(2, portfolios.get(portfolioCode(t.portfolioNo())));
                ps.setLong(3, bonds.get(data.bonds().get(t.bondNo() - 1).code()));
                ps.setString(4, t.side());
                ps.setDate(5, Date.valueOf(t.tradeDate()));
                ps.setString(6, t.cycle());
                ps.setDate(7, Date.valueOf(t.settlementDate()));
                ps.setLong(8, t.quantity());
                ps.setBigDecimal(9, t.cleanPrice());
                ps.addBatch();
                if (++n % BATCH == 0) {
                    ps.executeBatch();
                }
                if (n % COMMIT_EVERY == 0) {
                    con.commit();
                }
            }
            ps.executeBatch();
        }
    }

    private static void insertAudit(Connection con, SeedData data, String commitHash) throws SQLException {
        SeedConfig c = data.config();
        long sells = data.trades().stream().filter(t -> "SELL".equals(t.side())).count();
        String after = "{\"seed\":%d,\"trades\":%d,\"sells\":%d,\"portfolios\":%d,\"bonds\":%d,\"commit\":\"%s\",\"digest\":\"%s\"}"
                .formatted(c.seed(), c.trades(), sells, c.portfolios(), c.bonds(),
                        commitHash.replaceAll("[^0-9A-Za-z._-]", "_"), data.digest());
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO change_audit (audit_id, entity_type, entity_id, "
                + "action, after_value, actor, occurred_at) VALUES (change_audit_seq.NEXTVAL, 'SEED_DATA', ?, 'SEED', "
                + "?, 'SEED', " + NOW + ")")) {
            ps.setString(1, String.valueOf(c.seed()));
            ps.setString(2, after);
            ps.executeUpdate();
        }
    }

    private static void gatherStatistics(Connection con) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute("BEGIN DBMS_STATS.GATHER_SCHEMA_STATS(USER); END;");
        }
    }
}
