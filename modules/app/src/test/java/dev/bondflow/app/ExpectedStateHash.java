package dev.bondflow.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * B11 상태 해시를 테스트 쪽에서 독립 계산한다. 이 형식이 구현 계약이다(J6 "상태 해시").
 *
 * <pre>
 * 행 문자열 = portfolio_id|bond_id|basis|quantity|book_amount|avg_acquired_date + "\n"
 *   - 숫자는 부호·구분자·앞자리 0 없는 10진 정수
 *   - avg_acquired_date는 YYYY-MM-DD, NULL이면 빈 문자열(행은 "...|book_amount|\n"로 끝난다)
 *   - "\n"(LF)은 마지막 행을 포함해 모든 행 끝에 붙는다
 * 정렬 = (portfolio_id, bond_id) 숫자 오름차순, basis 문자열 오름차순(EXECUTION &lt; SETTLEMENT)
 * 해시 = 모든 행 문자열을 UTF-8로 차례로 넣은 SHA-256, 소문자 hex 64자. 행이 없으면 빈 입력의 SHA-256
 * 범위 = 기준별: 대사·마감 실행의 stateHash는 그 기준 POSITION 전체, 포트폴리오 결과의 stateHash는 그 기준·그 포트폴리오 행
 * 수량 0 행(전량 매도 뒤 남은 POSITION 행)도 해시에 들어간다
 * </pre>
 *
 * 손계산 예시와 sha256sum으로 따로 구한 값은 docs/conventions/golden-cases.md "B11 상태 해시".
 */
final class ExpectedStateHash {

    /** 빈 입력의 SHA-256. 그 기준에 POSITION 행이 하나도 없을 때의 해시. */
    static final String EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private ExpectedStateHash() {
    }

    /** POSITION(또는 스냅샷) 한 행. avgAcquiredDate는 null 가능. */
    record Row(long portfolioId, long bondId, String basis, long quantity, long bookAmount,
               LocalDate avgAcquiredDate) {

        static Row of(long portfolioId, long bondId, String basis, long quantity, long bookAmount, String avg) {
            return new Row(portfolioId, bondId, basis, quantity, bookAmount, avg == null ? null : LocalDate.parse(avg));
        }

        String line() {
            return portfolioId + "|" + bondId + "|" + basis + "|" + quantity + "|" + bookAmount + "|"
                    + (avgAcquiredDate == null ? "" : avgAcquiredDate.toString()) + "\n";
        }
    }

    static final Comparator<Row> ORDER = Comparator.comparingLong(Row::portfolioId)
            .thenComparingLong(Row::bondId)
            .thenComparing(Row::basis);

    /** 행을 B11 순서로 정렬한 뒤 해시를 계산한다(입력 순서와 무관). */
    static String of(List<Row> rows) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        rows.stream().sorted(ORDER).forEach(r -> digest.update(r.line().getBytes(StandardCharsets.UTF_8)));
        return HexFormat.of().formatHex(digest.digest());
    }

    static String of(Row... rows) {
        return of(List.of(rows));
    }

    /** DB의 그 기준 POSITION 행 전부(B11 순서). */
    static List<Row> positionRows(JdbcTemplate jdbc, String basis) {
        return jdbc.query("""
                SELECT portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date
                  FROM position
                 WHERE basis = ?
                 ORDER BY portfolio_id, bond_id, basis
                """, (rs, i) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getLong(5),
                rs.getDate(6) == null ? null : rs.getDate(6).toLocalDate()), basis);
    }

    /** DB의 그 기준·그 포트폴리오 POSITION 행(B11 순서). */
    static List<Row> positionRows(JdbcTemplate jdbc, String basis, long portfolioId) {
        return positionRows(jdbc, basis).stream().filter(r -> r.portfolioId() == portfolioId).toList();
    }

    /** DB의 (업무일, 기준) 스냅샷 행(B11 순서). */
    static List<Row> snapshotRows(JdbcTemplate jdbc, String bizDate, String basis) {
        return jdbc.query("""
                SELECT portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date
                  FROM position_day_snapshot
                 WHERE biz_date = TO_DATE(?, 'YYYY-MM-DD') AND basis = ?
                 ORDER BY portfolio_id, bond_id, basis
                """, (rs, i) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getLong(5),
                rs.getDate(6) == null ? null : rs.getDate(6).toLocalDate()), bizDate, basis);
    }
}
