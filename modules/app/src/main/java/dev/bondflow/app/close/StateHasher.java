package dev.bondflow.app.close;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.util.HexFormat;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 상태 해시(B11). POSITION을 (portfolio_id, bond_id, basis) 순으로 커서로 읽어
 * "portfolio_id|bond_id|basis|quantity|book_amount|avg_acquired_date\n"을 SHA-256에 차례로 넣는다.
 * avg_acquired_date가 NULL이면 빈 문자열, 날짜는 YYYY-MM-DD. 결과는 소문자 hex 64자.
 */
@Component
public class StateHasher {

    private final JdbcTemplate jdbc;

    public StateHasher(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 그 기준 POSITION 전체의 해시. */
    public String hash(Basis basis) {
        return digest("SELECT portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date FROM position "
                + "WHERE basis = ? ORDER BY portfolio_id, bond_id, basis", basis.name());
    }

    /** 그 기준, 그 포트폴리오 POSITION의 해시. */
    public String hash(Basis basis, long portfolioId) {
        return digest("SELECT portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date FROM position "
                + "WHERE basis = ? AND portfolio_id = ? ORDER BY portfolio_id, bond_id, basis", basis.name(), portfolioId);
    }

    private String digest(String sql, Object... args) {
        MessageDigest md = sha256();
        jdbc.query(con -> {
            var ps = con.prepareStatement(sql);
            ps.setFetchSize(1000);
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps;
        }, rs -> {
            Date acquired = rs.getDate("avg_acquired_date");
            String line = rs.getLong("portfolio_id") + "|" + rs.getLong("bond_id") + "|" + rs.getString("basis") + "|"
                    + rs.getLong("quantity") + "|" + rs.getLong("book_amount") + "|"
                    + (acquired == null ? "" : acquired.toLocalDate().toString()) + "\n";
            md.update(line.getBytes(StandardCharsets.UTF_8));
        });
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
