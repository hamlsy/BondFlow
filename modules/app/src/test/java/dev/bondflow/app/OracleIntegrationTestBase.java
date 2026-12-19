package dev.bondflow.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

/**
 * 통합 테스트 공용 베이스(1주차 + 2주차 마감 도우미).
 *
 * <ul>
 *   <li>Oracle 컨테이너는 JVM 안에서 한 번만 띄운다(static 싱글턴). 클래스가 바뀌어도 Spring 컨텍스트 캐시와 함께 재사용한다.
 *       종료는 Testcontainers Ryuk가 맡는다.</li>
 *   <li>Docker가 없으면 {@code disabledWithoutDocker}로 클래스 전체를 건너뛴다(컨테이너도 띄우지 않는다).</li>
 *   <li>각 테스트 전에 거래·반영·감사·잔고 테이블을 FK 순서로 지우고, BUSINESS_DAY 상태를 OPEN/NOT_STARTED로 되돌린 뒤
 *       기준 정보 픽스처(합성 이름)를 다시 넣는다. BUSINESS_DAY 행 자체는 앱 기동 시 만든 것을 그대로 둔다.</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
abstract class OracleIntegrationTestBase {

    @ServiceConnection
    static final OracleContainer ORACLE = new OracleContainer(OracleSmokeTest.ORACLE_IMAGE)
            .withStartupTimeout(Duration.ofMinutes(10))
            .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("oracle-container")));

    static {
        // Docker가 없으면 띄우지 않는다. 이 경우 @Testcontainers(disabledWithoutDocker = true)가 테스트를 건너뛴다.
        if (DockerClientFactory.instance().isDockerAvailable()) {
            ORACLE.start();
        }
    }

    // ---- 픽스처 ID (API가 시퀀스로 만드는 ID와 겹치지 않게 큰 값을 쓴다) ----
    static final long PARTICIPANT_ID = 9_100_001L;
    /** ACTIVE 포트폴리오 A */
    static final long PORTFOLIO_A = 9_200_001L;
    /** ACTIVE 포트폴리오 B */
    static final long PORTFOLIO_B = 9_200_002L;
    /** CLOSED 포트폴리오 */
    static final long PORTFOLIO_CLOSED = 9_200_003L;
    /** ACTIVE 고정금리채, face_unit 10,000, 반기 이표 */
    static final long BOND_X = 9_300_001L;
    /** ACTIVE 고정금리채, face_unit 10,000, 반기 이표 */
    static final long BOND_Y = 9_300_002L;
    /** MATURED 채권 */
    static final long BOND_MATURED = 9_300_003L;
    static final long FACE_UNIT = 10_000L;

    static final String ACTOR = "OPERATOR";

    /** FK 순서로 지울 테이블. 자식 → 부모 순. */
    private static final List<String> DELETE_ORDER = List.of(
            "precheck_error",
            "close_step",
            "close_portfolio_result",
            "trade_posting",
            "cashflow_posting",
            "position_day_snapshot",
            "close_execution",
            "change_audit",
            "position",
            "bond_holding_summary",
            "trade_intake",
            "bond_coupon_schedule",
            "bond_instrument",
            "portfolio",
            "participant");

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected MockMvc mvc;

    /**
     * Spring Batch 메타 테이블(V3). 테스트 사이에서만 비워 새 DB처럼 만든다. 한 테스트 안의 롤백 → 재마감은 그대로 남으므로
     * JobInstance 키 충돌은 여전히 테스트가 잡는다. V3가 아직 없는 스키마에서도 돌도록 있는 테이블만 지운다.
     */
    private static final List<String> BATCH_DELETE_ORDER = List.of(
            "BATCH_STEP_EXECUTION_CONTEXT",
            "BATCH_STEP_EXECUTION",
            "BATCH_JOB_EXECUTION_CONTEXT",
            "BATCH_JOB_EXECUTION_PARAMS",
            "BATCH_JOB_EXECUTION",
            "BATCH_JOB_INSTANCE");

    @BeforeEach
    void resetDatabase() {
        List<String> existing = jdbc.queryForList("SELECT table_name FROM user_tables WHERE table_name LIKE 'BATCH\\_%' ESCAPE '\\'",
                String.class);
        for (String table : BATCH_DELETE_ORDER) {
            if (existing.contains(table)) {
                jdbc.update("DELETE FROM " + table);
            }
        }
        for (String table : DELETE_ORDER) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("""
                UPDATE business_day
                   SET intake_status = 'OPEN',
                       execution_close_status = 'NOT_STARTED',
                       settlement_close_status = 'NOT_STARTED'
                 WHERE intake_status <> 'OPEN'
                    OR execution_close_status <> 'NOT_STARTED'
                    OR settlement_close_status <> 'NOT_STARTED'
                """);
        insertReferenceFixtures();
    }

    private void insertReferenceFixtures() {
        jdbc.update("INSERT INTO participant (participant_id, participant_name, participant_type) VALUES (?, ?, ?)",
                PARTICIPANT_ID, "합성 운용사 1", "ASSET_MANAGER");

        insertPortfolio(PORTFOLIO_A, "TP-A", "합성 포트폴리오 A", "ACTIVE");
        insertPortfolio(PORTFOLIO_B, "TP-B", "합성 포트폴리오 B", "ACTIVE");
        insertPortfolio(PORTFOLIO_CLOSED, "TP-C", "합성 포트폴리오 C(종료)", "CLOSED");

        insertFixedBond(BOND_X, "TB-X", "합성 고정금리채 X", "2025-03-15", "2028-03-15", "0.035000", "ACTIVE");
        insertFixedBond(BOND_Y, "TB-Y", "합성 고정금리채 Y", "2025-06-10", "2027-06-10", "0.030000", "ACTIVE");
        insertFixedBond(BOND_MATURED, "TB-M", "합성 고정금리채 M(만기)", "2023-01-10", "2025-01-10", "0.040000", "MATURED");

        // BOND_X 이표 일정 일부(반기, 3/15·9/15). 2026-03-15는 일요일이라 지급일은 2026-03-16.
        insertCoupon(BOND_X, 1, "2025-03-15", "2025-09-15", "2025-09-15", "0.035000", "N");
        insertCoupon(BOND_X, 2, "2025-09-15", "2026-03-15", "2026-03-16", "0.035000", "N");
        insertCoupon(BOND_X, 3, "2026-03-15", "2026-09-15", "2026-09-15", "0.035000", "N");
        // BOND_Y 이표 일정 일부(반기, 6/10·12/10)
        insertCoupon(BOND_Y, 1, "2025-06-10", "2025-12-10", "2025-12-10", "0.030000", "N");
        insertCoupon(BOND_Y, 2, "2025-12-10", "2026-06-10", "2026-06-10", "0.030000", "N");
    }

    private void insertPortfolio(long id, String code, String name, String status) {
        jdbc.update("""
                INSERT INTO portfolio (portfolio_id, participant_id, portfolio_code, portfolio_name, status)
                VALUES (?, ?, ?, ?, ?)
                """, id, PARTICIPANT_ID, code, name, status);
    }

    private void insertFixedBond(long id, String code, String name, String issue, String maturity,
                                 String couponRate, String status) {
        jdbc.update("""
                INSERT INTO bond_instrument (bond_id, bond_code, bond_name, bond_type, issue_date, maturity_date,
                                             coupon_rate, coupon_frequency, face_unit, day_count_convention, status)
                VALUES (?, ?, ?, 'FIXED', TO_DATE(?, 'YYYY-MM-DD'), TO_DATE(?, 'YYYY-MM-DD'),
                        TO_NUMBER(?), 2, ?, 'ACT_ACT_ICMA', ?)
                """, id, code, name, issue, maturity, couponRate, FACE_UNIT, status);
    }

    private void insertCoupon(long bondId, int seq, String start, String end, String payment,
                              String rate, String isFinal) {
        jdbc.update("""
                INSERT INTO bond_coupon_schedule (bond_id, coupon_seq, period_start, period_end, payment_date,
                                                  coupon_rate, is_final)
                VALUES (?, ?, TO_DATE(?, 'YYYY-MM-DD'), TO_DATE(?, 'YYYY-MM-DD'), TO_DATE(?, 'YYYY-MM-DD'),
                        TO_NUMBER(?), ?)
                """, bondId, seq, start, end, payment, rate, isFinal);
    }

    // ---- 도우미 ----

    /** 현재 업무일을 {@code date}로 옮긴다: 그 앞의 영업일을 모두 체결 마감 COMPLETED로 바꾼다. */
    protected void moveCurrentBusinessDayTo(String date) {
        jdbc.update("""
                UPDATE business_day
                   SET execution_close_status = 'COMPLETED'
                 WHERE is_business_day = 'Y'
                   AND biz_date < TO_DATE(?, 'YYYY-MM-DD')
                """, date);
    }

    protected void setExecutionCloseStatus(String date, String status) {
        jdbc.update("UPDATE business_day SET execution_close_status = ? WHERE biz_date = TO_DATE(?, 'YYYY-MM-DD')",
                status, date);
    }

    protected void setIntakeStatus(String date, String status) {
        jdbc.update("UPDATE business_day SET intake_status = ? WHERE biz_date = TO_DATE(?, 'YYYY-MM-DD')",
                status, date);
    }

    /** API를 거치지 않고 거래 행을 직접 넣는다(대사·제약 테스트용). trade_date는 2026-01-02. */
    protected void insertTradeRow(long tradeId, String tradeRef, long portfolioId, long bondId, String side,
                                  String cycle, String settlementDate, long quantity, String cleanPrice) {
        jdbc.update("""
                INSERT INTO trade_intake (trade_id, trade_ref, portfolio_id, bond_id, side, trade_date,
                                          settlement_cycle, settlement_date, quantity, clean_price, status, created_by)
                VALUES (?, ?, ?, ?, ?, DATE '2026-01-02', ?, TO_DATE(?, 'YYYY-MM-DD'), ?, TO_NUMBER(?), 'ACTIVE', ?)
                """, tradeId, tradeRef, portfolioId, bondId, side, cycle, settlementDate, quantity, cleanPrice, ACTOR);
    }

    protected void insertCloseExecutionRow(long closeExecutionId, String bizDate, String basis, String status) {
        jdbc.update("""
                INSERT INTO close_execution (close_execution_id, biz_date, basis, close_scope, status, requested_by,
                                             logic_version)
                VALUES (?, TO_DATE(?, 'YYYY-MM-DD'), ?, 'FULL', ?, ?, 'test-fixture')
                """, closeExecutionId, bizDate, basis, status, ACTOR);
    }

    /** posting_status ACTIVE면 rolledBackBy는 null, ROLLED_BACK이면 close_execution_id를 준다. */
    protected void insertTradePostingRow(long postingId, long tradeId, String basis, String postingStatus,
                                         Long rolledBackBy, long closeExecutionId, long quantityDelta,
                                         long amountDelta) {
        jdbc.update("""
                INSERT INTO trade_posting (posting_id, trade_id, basis, posting_kind, posting_status, rolled_back_by,
                                           biz_date, close_execution_id, quantity_delta, amount_delta)
                VALUES (?, ?, ?, 'NORMAL', ?, ?, DATE '2026-01-02', ?, ?, ?)
                """, postingId, tradeId, basis, postingStatus, rolledBackBy, closeExecutionId, quantityDelta,
                amountDelta);
    }

    protected void insertPositionRow(long portfolioId, long bondId, String basis, long quantity, long bookAmount) {
        jdbc.update("""
                INSERT INTO position (portfolio_id, bond_id, basis, quantity, book_amount)
                VALUES (?, ?, ?, ?, ?)
                """, portfolioId, bondId, basis, quantity, bookAmount);
    }

    protected void insertHoldingSummaryRow(long bondId, String basis, long totalQuantity) {
        jdbc.update("INSERT INTO bond_holding_summary (bond_id, basis, total_quantity) VALUES (?, ?, ?)",
                bondId, basis, totalQuantity);
    }

    protected Map<String, Object> businessDayRow(String date) {
        return jdbc.queryForMap("SELECT * FROM business_day WHERE biz_date = TO_DATE(?, 'YYYY-MM-DD')", date);
    }

    static final java.time.ZoneId SEOUL = java.time.ZoneId.of("Asia/Seoul");
    static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);

    /** 응답 시각이 +09:00 오프셋을 갖고 지금(서울) ±5분 안인지 확인한다. */
    protected static void assertSeoulNow(String isoOffsetDateTime) {
        java.time.OffsetDateTime actual = java.time.OffsetDateTime.parse(isoOffsetDateTime);
        org.assertj.core.api.Assertions.assertThat(actual.getOffset())
                .as("오프셋: %s", isoOffsetDateTime).isEqualTo(java.time.ZoneOffset.ofHours(9));
        java.time.OffsetDateTime now = java.time.OffsetDateTime.now(SEOUL);
        org.assertj.core.api.Assertions.assertThat(Duration.between(actual, now).abs())
                .as("지금(서울 %s)과의 차이: %s", now, isoOffsetDateTime).isLessThanOrEqualTo(CLOCK_TOLERANCE);
    }

    /** 시간대 없는 DB TIMESTAMP가 서울 벽시계 기준 지금 ±5분 안인지 확인한다. */
    protected static void assertSeoulNow(java.time.LocalDateTime actual) {
        java.time.LocalDateTime now = java.time.LocalDateTime.now(SEOUL);
        org.assertj.core.api.Assertions.assertThat(Duration.between(actual, now).abs())
                .as("지금(서울 %s)과의 차이: %s", now, actual).isLessThanOrEqualTo(CLOCK_TOLERANCE);
    }

    protected java.time.LocalDateTime latestAuditOccurredAt() {
        java.sql.Timestamp ts = jdbc.queryForObject(
                "SELECT occurred_at FROM change_audit ORDER BY audit_id DESC FETCH FIRST 1 ROWS ONLY",
                java.sql.Timestamp.class);
        return ts.toLocalDateTime();
    }

    protected int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    // ---- 2주차: 거래·마감 API 도우미 ----

    /** 마감 실행 완료 대기 한도. 시작·재시작은 202 비동기다(J3). */
    static final Duration CLOSE_RUN_TIMEOUT = Duration.ofSeconds(60);
    static final String EXECUTION = "EXECUTION";
    static final String SETTLEMENT = "SETTLEMENT";

    /** 응답에 없는 선택 속성(예: failureReason)은 PathNotFound 대신 null로 읽는다. */
    static final com.jayway.jsonpath.ParseContext LENIENT_JSON = com.jayway.jsonpath.JsonPath.using(
            com.jayway.jsonpath.Configuration.defaultConfiguration()
                    .addOptions(com.jayway.jsonpath.Option.DEFAULT_PATH_LEAF_TO_NULL));

    protected static String tradeRequestJson(String tradeRef, long portfolioId, long bondId, String side,
                                             String tradeDate, String cycle, long quantity, String cleanPrice,
                                             String reason) {
        String reasonField = reason == null ? "" : ",\n  \"reason\": \"" + reason + "\"";
        return """
                {
                  "tradeRef": "%s",
                  "portfolioId": %d,
                  "bondId": %d,
                  "side": "%s",
                  "tradeDate": "%s",
                  "settlementCycle": "%s",
                  "quantity": %d,
                  "cleanPrice": %s%s
                }
                """.formatted(tradeRef, portfolioId, bondId, side, tradeDate, cycle, quantity, cleanPrice, reasonField);
    }

    protected org.springframework.test.web.servlet.ResultActions postTradeRequest(String json) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/trades")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(json));
    }

    /** API로 거래를 등록하고 tradeId를 돌려준다(201 기대). */
    protected long enterTrade(String tradeRef, long portfolioId, long bondId, String side, String tradeDate,
                              String cycle, long quantity, String cleanPrice) throws Exception {
        return enterTrade(tradeRequestJson(tradeRef, portfolioId, bondId, side, tradeDate, cycle, quantity,
                cleanPrice, null));
    }

    protected long enterTrade(String json) throws Exception {
        String body = postTradeRequest(json)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.tradeId")).longValue();
    }

    protected org.springframework.test.web.servlet.ResultActions cancelTrade(long tradeId, String reason)
            throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/trades/{tradeId}/cancel", tradeId);
        if (reason != null) {
            request.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("{\"reason\": \"" + reason + "\"}");
        }
        return mvc.perform(request);
    }

    protected long tradeIdOf(String tradeRef) {
        return jdbc.queryForObject("SELECT trade_id FROM trade_intake WHERE trade_ref = ?", Long.class, tradeRef);
    }

    /** 입력 마감 플래그를 API로 닫는다(I1). */
    protected void closeIntake(String date) throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/business-days/{date}/intake:close", date))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }

    protected static String closeRunJson(String bizDate, String basis, String scope, long... portfolioIds) {
        String ids = portfolioIds.length == 0 ? ""
                : ",\n  \"portfolioIds\": " + java.util.Arrays.toString(portfolioIds);
        return """
                {
                  "bizDate": "%s",
                  "basis": "%s",
                  "scope": "%s"%s
                }
                """.formatted(bizDate, basis, scope, ids);
    }

    protected org.springframework.test.web.servlet.ResultActions postCloseRun(String json) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/close-runs")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(json));
    }

    /** 마감을 시작하고(202 기대) closeRunId를 돌려준다. 끝날 때까지 기다리지 않는다. */
    protected long startCloseRun(String json) throws Exception {
        String body = postCloseRun(json)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.closeRunId")).longValue();
    }

    /**
     * GET /api/close-runs/{id}를 status가 REQUESTED·RUNNING이 아닐 때까지 폴링한다(최대 60초).
     *
     * @return 마지막 응답 JSON
     */
    protected com.jayway.jsonpath.DocumentContext awaitCloseRun(long closeRunId) throws Exception {
        long deadline = System.nanoTime() + CLOSE_RUN_TIMEOUT.toNanos();
        String status;
        com.jayway.jsonpath.DocumentContext doc;
        do {
            String body = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/close-runs/{id}", closeRunId))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andReturn().getResponse().getContentAsString();
            doc = LENIENT_JSON.parse(body);
            status = doc.read("$.status");
            if (!"REQUESTED".equals(status) && !"RUNNING".equals(status)) {
                return doc;
            }
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("마감 실행 " + closeRunId + "이 " + CLOSE_RUN_TIMEOUT + " 안에 끝나지 않음. 마지막 상태: "
                + status);
    }

    /** FULL 마감을 시작하고 끝날 때까지 기다린다. */
    protected com.jayway.jsonpath.DocumentContext runClose(String bizDate, String basis) throws Exception {
        return awaitCloseRun(startCloseRun(closeRunJson(bizDate, basis, "FULL")));
    }

    /** PARTIAL 마감을 시작하고 끝날 때까지 기다린다. */
    protected com.jayway.jsonpath.DocumentContext runPartialClose(String bizDate, String basis, long... portfolioIds)
            throws Exception {
        return awaitCloseRun(startCloseRun(closeRunJson(bizDate, basis, "PARTIAL", portfolioIds)));
    }

    /** FULL 마감이 COMPLETED로 끝나야 하는 경우. closeRunId를 돌려준다. */
    protected long runCloseExpectCompleted(String bizDate, String basis) throws Exception {
        com.jayway.jsonpath.DocumentContext run = runClose(bizDate, basis);
        org.assertj.core.api.Assertions.assertThat((String) run.read("$.status"))
                .as("마감 %s %s: %s", bizDate, basis, run.jsonString()).isEqualTo("COMPLETED");
        return ((Number) run.read("$.closeRunId")).longValue();
    }

    /** 입력 마감 → 체결 마감 FULL(COMPLETED 기대). closeRunId를 돌려준다. */
    protected long closeExecutionDay(String bizDate) throws Exception {
        closeIntake(bizDate);
        return runCloseExpectCompleted(bizDate, EXECUTION);
    }

    protected org.springframework.test.web.servlet.ResultActions rollback(long closeRunId, String reason)
            throws Exception {
        String body = reason == null ? "{}" : "{\"reason\": \"" + reason + "\"}";
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/close-runs/{id}/rollback", closeRunId)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body));
    }

    protected com.jayway.jsonpath.DocumentContext getJson(String path, Object... vars) throws Exception {
        String body = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path, vars))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse().getContentAsString();
        return LENIENT_JSON.parse(body);
    }

    /** GET /api/reconciliation?bizDate=&basis= */
    protected com.jayway.jsonpath.DocumentContext reconciliation(String bizDate, String basis) throws Exception {
        return getJson("/api/reconciliation?bizDate={d}&basis={b}", bizDate, basis);
    }

    /** 대사 API passed=true이고 INV-01·02의 불일치가 0인지 확인한다. 응답의 stateHash를 돌려준다. */
    protected String assertReconciliationPassed(String bizDate, String basis) throws Exception {
        com.jayway.jsonpath.DocumentContext recon = reconciliation(bizDate, basis);
        org.assertj.core.api.Assertions.assertThat((Boolean) recon.read("$.passed"))
                .as("대사 %s %s: %s", bizDate, basis, recon.jsonString()).isTrue();
        List<Number> mismatches = recon.read("$.checks[*].mismatchCount");
        org.assertj.core.api.Assertions.assertThat(mismatches).as("checks: %s", recon.jsonString())
                .allMatch(n -> n.longValue() == 0L);
        return recon.read("$.stateHash");
    }

    /** 대사 API의 stateHash(그 기준 POSITION 전체). */
    protected String stateHash(String basis, String bizDate) throws Exception {
        return reconciliation(bizDate, basis).read("$.stateHash");
    }

    /** GET /api/close-runs/{id}/portfolios 중 한 포트폴리오의 결과. 없으면 AssertionError. */
    protected Map<String, Object> portfolioResult(long closeRunId, long portfolioId) throws Exception {
        List<Map<String, Object>> results = getJson("/api/close-runs/{id}/portfolios", closeRunId).read("$");
        return results.stream()
                .filter(r -> ((Number) r.get("portfolioId")).longValue() == portfolioId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("포트폴리오 결과 없음: " + portfolioId + " in " + results));
    }

    protected List<Map<String, Object>> precheckErrors(long closeRunId) throws Exception {
        return getJson("/api/close-runs/{id}/precheck-errors", closeRunId).read("$");
    }

    /** problem+json 오류 응답의 HTTP 상태와 code를 확인한다. */
    protected static void assertProblem(org.springframework.test.web.servlet.ResultActions actions, int httpStatus,
                                        String code) throws Exception {
        actions.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is(httpStatus))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentTypeCompatibleWith(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                        .value(code));
    }

    // ---- 2주차: DB 검증 도우미 ----

    protected String executionCloseStatus(String date) {
        return (String) businessDayRow(date).get("EXECUTION_CLOSE_STATUS");
    }

    protected String settlementCloseStatus(String date) {
        return (String) businessDayRow(date).get("SETTLEMENT_CLOSE_STATUS");
    }

    /** 그 기준 POSITION 행(B11 순서). */
    protected List<ExpectedStateHash.Row> positions(String basis) {
        return ExpectedStateHash.positionRows(jdbc, basis);
    }

    protected List<ExpectedStateHash.Row> positions(String basis, long portfolioId) {
        return ExpectedStateHash.positionRows(jdbc, basis, portfolioId);
    }

    protected List<ExpectedStateHash.Row> snapshots(String bizDate, String basis) {
        return ExpectedStateHash.snapshotRows(jdbc, bizDate, basis);
    }

    /** 거래 한 건의 그 기준 ACTIVE 반영 행 수. */
    protected int activePostingCount(long tradeId, String basis) {
        return count("SELECT COUNT(*) FROM trade_posting WHERE trade_id = ? AND basis = ? AND posting_status = 'ACTIVE'",
                tradeId, basis);
    }

    /** 같은 (거래, 기준)에 ACTIVE 반영이 2행 이상인 키 수. 항상 0이어야 한다(INV-04). */
    protected int duplicateActivePostingKeys() {
        return count("""
                SELECT COUNT(*) FROM (
                    SELECT trade_id, basis FROM trade_posting WHERE posting_status = 'ACTIVE'
                     GROUP BY trade_id, basis HAVING COUNT(*) > 1)
                """);
    }

    /** 거래의 그 기준 ACTIVE 반영 행. 정확히 1행이어야 한다. */
    protected Map<String, Object> activePosting(String tradeRef, String basis) {
        return jdbc.queryForMap("""
                SELECT tp.* FROM trade_posting tp JOIN trade_intake t ON t.trade_id = tp.trade_id
                 WHERE t.trade_ref = ? AND tp.basis = ? AND tp.posting_status = 'ACTIVE'
                """, tradeRef, basis);
    }

    /** 어느 기준이든 수량·장부금액이 음수인 POSITION 행 수(INV-17). */
    protected int negativePositionCount() {
        return count("SELECT COUNT(*) FROM position WHERE quantity < 0 OR book_amount < 0");
    }

    protected long holdingSummary(long bondId, String basis) {
        List<Long> values = jdbc.queryForList(
                "SELECT total_quantity FROM bond_holding_summary WHERE bond_id = ? AND basis = ?", Long.class,
                bondId, basis);
        return values.isEmpty() ? 0L : values.get(0);
    }

    protected static long asLong(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    /** 저장소 루트의 tests/sql 파일을 읽는다. Gradle 테스트 작업 디렉터리(modules/app)에서 위로 올라가며 찾는다. */
    protected static String readReconciliationSql(String fileName) {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("tests").resolve("sql").resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                try {
                    return Files.readString(candidate, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new IllegalStateException("대사 SQL을 읽지 못함: " + candidate, e);
                }
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("tests/sql/" + fileName + " 을 찾지 못함");
    }
}
