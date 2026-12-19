package dev.bondflow.app.close;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대사(INV-01, INV-02, INV-03). tests/sql의 SQL(빌드 때 classpath:reconciliation/으로 복사)을 그대로 실행한다.
 * 결과가 0행이면 통과다. SQL에 :bizDate, :basis 이름 파라미터가 있으면 값을 넣는다.
 * 결과에 basis 컬럼이 있으면 요청한 기준의 행만 센다.
 */
@Service
public class ReconciliationService {

    private static final int SAMPLE = 20;

    private final NamedParameterJdbcTemplate jdbc;
    private final CloseDao dao;
    private final StateHasher hasher;
    private final Map<String, String> sqlById;

    public ReconciliationService(NamedParameterJdbcTemplate jdbc, CloseDao dao, StateHasher hasher) {
        this.jdbc = jdbc;
        this.dao = dao;
        this.hasher = hasher;
        this.sqlById = load();
    }

    public record Check(String id, boolean skipped, int mismatchCount, List<Map<String, Object>> sample) {
    }

    public record Result(LocalDate bizDate, Basis basis, boolean passed, String stateHash, List<Check> checks) {
    }

    @Transactional(readOnly = true)
    public Result reconcile(LocalDate bizDate, Basis basis) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("bizDate", Date.valueOf(bizDate))
                .addValue("basis", basis.name());
        List<Check> checks = new ArrayList<>();
        for (Map.Entry<String, String> e : sqlById.entrySet()) {
            if ("INV-03".equals(e.getKey()) && !bizDate.equals(inv03Target(basis))) {
                checks.add(new Check(e.getKey(), true, 0, List.of()));
                continue;
            }
            List<Map<String, Object>> rows = jdbc.queryForList(e.getValue(), params).stream()
                    .filter(r -> matchesBasis(r, basis)).toList();
            checks.add(new Check(e.getKey(), false, rows.size(), rows.stream().limit(SAMPLE).map(this::lowerKeys).toList()));
        }
        boolean passed = checks.stream().allMatch(c -> c.mismatchCount() == 0);
        return new Result(bizDate, basis, passed, hasher.hash(basis), checks);
    }

    /** INV-03 검사 대상: 그 기준에서 NOT_STARTED가 아닌 가장 늦은 업무일이 COMPLETED이면 그 날, 아니면 null. */
    private LocalDate inv03Target(Basis basis) {
        Date d = dao.jdbc().queryForObject("SELECT MAX(biz_date) FROM business_day WHERE " + basis.statusColumn()
                + " <> 'NOT_STARTED'", Date.class);
        if (d == null) {
            return null;
        }
        String status = dao.dayStatus(d.toLocalDate(), basis);
        return "COMPLETED".equals(status) ? d.toLocalDate() : null;
    }

    private static boolean matchesBasis(Map<String, Object> row, Basis basis) {
        for (Map.Entry<String, Object> c : row.entrySet()) {
            if ("basis".equalsIgnoreCase(c.getKey())) {
                return basis.name().equals(String.valueOf(c.getValue()));
            }
        }
        return true;
    }

    private Map<String, Object> lowerKeys(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        row.forEach((k, v) -> out.put(k.toLowerCase(), v instanceof java.sql.Timestamp ts ? ts.toString() : v));
        return out;
    }

    /** reconciliation/invNN_*.sql → "INV-NN". 파일 이름 순. */
    private static Map<String, String> load() {
        try {
            Resource[] files = new PathMatchingResourcePatternResolver().getResources("classpath:reconciliation/inv*.sql");
            Map<String, String> out = new LinkedHashMap<>();
            Arrays.stream(files).sorted(Comparator.comparing(Resource::getFilename)).forEach(r -> {
                String name = r.getFilename();
                String id = "INV-" + name.substring(3, 5);
                try {
                    out.put(id, r.getContentAsString(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
