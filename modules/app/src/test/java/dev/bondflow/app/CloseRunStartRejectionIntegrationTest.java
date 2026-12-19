package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 마감 시작 거부. 계약: api/openapi.yaml POST /api/close-runs "시작 조건(위에서부터 검사)".
 * 거부되면 마감 실행 행이 생기지 않고 업무일 상태가 바뀌지 않는다.
 *
 * <p>근거: I1(INTAKE_OPEN), H2·INV-15(EXECUTION_CLOSE_NOT_COMPLETED), Q8·H1(기준별 PREVIOUS_DAY_NOT_COMPLETED),
 * B9(CLOSE_NOT_STARTABLE), H5·J6(PORTFOLIO_NOT_PENDING).
 */
@DisplayName("마감 시작 거부")
class CloseRunStartRejectionIntegrationTest extends CloseIntegrationTestBase {

    private int closeRunCount() {
        return count("SELECT COUNT(*) FROM close_execution");
    }

    private void assertNothingStarted(String date) {
        assertThat(closeRunCount()).as("마감 실행 행").isZero();
        assertThat(executionCloseStatus(date)).isEqualTo("NOT_STARTED");
        assertThat(settlementCloseStatus(date)).isEqualTo("NOT_STARTED");
    }

    // I1
    @Test
    @DisplayName("입력 마감 플래그가 OPEN인 날의 체결 마감은 409 INTAKE_OPEN")
    void intakeOpenRejectsExecutionClose() throws Exception {
        enterFlowTrades();

        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "FULL")), 409, "INTAKE_OPEN");
        assertNothingStarted(D1);
        assertThat(count("SELECT COUNT(*) FROM trade_posting")).isZero();
    }

    // H2, INV-15 (체결 마감 D 미완료 시 결제 마감 D 시작 거부)
    @Test
    @DisplayName("INV-15: 체결 마감 D가 COMPLETED가 아니면 결제 마감 D는 409 EXECUTION_CLOSE_NOT_COMPLETED")
    void settlementRequiresExecutionCompleted() throws Exception {
        enterFlowTrades();
        closeIntake(D1);

        assertProblem(postCloseRun(closeRunJson(D1, SETTLEMENT, "FULL")), 409, "EXECUTION_CLOSE_NOT_COMPLETED");
        assertNothingStarted(D1);
    }

    // INV-15: 체결 D가 PARTIAL(보류 포트폴리오 있음)이어도 결제 D는 시작할 수 없다
    @Test
    @DisplayName("INV-15: 체결 마감 D가 PARTIAL이어도 결제 마감 D는 409 EXECUTION_CLOSE_NOT_COMPLETED")
    void settlementRejectedWhileExecutionPartial() throws Exception {
        enterTrade("P-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000"); // PRICE_OUT_OF_RANGE
        enterIsolationTradesForB();
        closeIntake(D1);
        assertThat((String) runClose(D1, EXECUTION).read("$.status")).isEqualTo("PARTIAL");

        int runs = closeRunCount();
        assertProblem(postCloseRun(closeRunJson(D1, SETTLEMENT, "FULL")), 409, "EXECUTION_CLOSE_NOT_COMPLETED");
        assertThat(closeRunCount()).isEqualTo(runs);
        assertThat(settlementCloseStatus(D1)).isEqualTo("NOT_STARTED");
    }

    // Q8, H1 (체결 기준)
    @Test
    @DisplayName("체결 기준 직전 영업일(D1)이 COMPLETED가 아니면 체결 마감 D2는 409 PREVIOUS_DAY_NOT_COMPLETED")
    void executionRequiresPreviousDayCompleted() throws Exception {
        closeIntake(D2);

        assertProblem(postCloseRun(closeRunJson(D2, EXECUTION, "FULL")), 409, "PREVIOUS_DAY_NOT_COMPLETED");
        assertNothingStarted(D2);
    }

    // Q8, H1 (결제 기준은 결제 기준 직전 영업일만 본다)
    @Test
    @DisplayName("결제 기준 직전 영업일(D1)이 NOT_STARTED면 체결 D2가 COMPLETED여도 결제 마감 D2는 409 PREVIOUS_DAY_NOT_COMPLETED")
    void settlementRequiresPreviousSettlementDayCompleted() throws Exception {
        enterFlowTrades();
        closeExecutionDay(D1);
        closeExecutionDay(D2);
        int runs = closeRunCount();

        assertProblem(postCloseRun(closeRunJson(D2, SETTLEMENT, "FULL")), 409, "PREVIOUS_DAY_NOT_COMPLETED");
        assertThat(closeRunCount()).isEqualTo(runs);
        assertThat(settlementCloseStatus(D2)).isEqualTo("NOT_STARTED");
    }

    // B9: 첫 영업일 예외
    @Test
    @DisplayName("캘린더 첫 영업일(2026-01-02)은 직전 영업일이 없어도 시작된다")
    void firstBusinessDayIsExempt() throws Exception {
        closeIntake(D1);
        runCloseExpectCompleted(D1, EXECUTION);
    }

    // B9
    @Test
    @DisplayName("이미 COMPLETED인 날을 FULL로 다시 시작하면 409 CLOSE_NOT_STARTABLE, 반영이 늘지 않는다")
    void fullOnCompletedDayIsNotStartable() throws Exception {
        enterFlowTrades();
        closeExecutionDay(D1);
        int runs = closeRunCount();
        int postings = count("SELECT COUNT(*) FROM trade_posting");

        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "FULL")), 409, "CLOSE_NOT_STARTABLE");
        assertThat(closeRunCount()).isEqualTo(runs);
        assertThat(count("SELECT COUNT(*) FROM trade_posting")).isEqualTo(postings);
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
    }

    // B9, H5
    @Test
    @DisplayName("NOT_STARTED인 날의 PARTIAL은 409 CLOSE_NOT_STARTABLE (PORTFOLIO_NOT_PENDING보다 먼저)")
    void partialOnNotStartedDayIsNotStartable() throws Exception {
        enterFlowTrades();
        closeIntake(D1);

        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "PARTIAL", PORTFOLIO_A)), 409, "CLOSE_NOT_STARTABLE");
        assertNothingStarted(D1);
    }

    // B9: PARTIAL은 PARTIAL인 날에만. COMPLETED인 날도 거부
    @Test
    @DisplayName("COMPLETED인 날의 PARTIAL도 409 CLOSE_NOT_STARTABLE")
    void partialOnCompletedDayIsNotStartable() throws Exception {
        enterFlowTrades();
        closeExecutionDay(D1);

        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "PARTIAL", PORTFOLIO_A)), 409, "CLOSE_NOT_STARTABLE");
    }

    // H5, J6
    @Test
    @DisplayName("PARTIAL 날에 COMPLETED 포트폴리오(B)를 지정하면 422 PORTFOLIO_NOT_PENDING, 마감 실행이 늘지 않는다")
    void partialWithCompletedPortfolioIsNotPending() throws Exception {
        enterTrade("P-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000"); // PRICE_OUT_OF_RANGE
        enterIsolationTradesForB();
        closeIntake(D1);
        assertThat((String) runClose(D1, EXECUTION).read("$.status")).isEqualTo("PARTIAL");
        int runs = closeRunCount();

        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "PARTIAL", PORTFOLIO_B)), 422, "PORTFOLIO_NOT_PENDING");
        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "PARTIAL", PORTFOLIO_A, PORTFOLIO_B)), 422,
                "PORTFOLIO_NOT_PENDING");
        assertThat(closeRunCount()).isEqualTo(runs);
        assertThat(executionCloseStatus(D1)).isEqualTo("PARTIAL");
    }

    // H5: 그날 결과가 없는 포트폴리오도 보류·실패가 아니므로 거부
    @Test
    @DisplayName("PARTIAL 날에 그날 마감 결과가 없는 포트폴리오(CLOSED 포트폴리오)를 지정해도 422 PORTFOLIO_NOT_PENDING")
    void partialWithUnrelatedPortfolioIsNotPending() throws Exception {
        enterTrade("P-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000");
        enterIsolationTradesForB();
        closeIntake(D1);
        runClose(D1, EXECUTION);

        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "PARTIAL", PORTFOLIO_CLOSED)), 422,
                "PORTFOLIO_NOT_PENDING");
    }

    // B10
    @Test
    @DisplayName("비영업일(2026-01-03 토)은 409 NOT_BUSINESS_DAY, 캘린더에 없는 날짜(2030-01-02)는 404 NOT_FOUND")
    void nonBusinessDayAndUnknownDate() throws Exception {
        assertProblem(postCloseRun(closeRunJson("2026-01-03", EXECUTION, "FULL")), 409, "NOT_BUSINESS_DAY");
        assertProblem(postCloseRun(closeRunJson("2030-01-02", EXECUTION, "FULL")), 404, "NOT_FOUND");
        assertThat(closeRunCount()).isZero();
    }

    // openapi CloseRunRequest: portfolioIds는 PARTIAL일 때 필수, FULL일 때 금지
    @Test
    @DisplayName("PARTIAL에 portfolioIds가 없거나 FULL에 portfolioIds가 있으면 400 VALIDATION_FAILED")
    void scopeAndPortfolioIdsMismatchIsValidationFailure() throws Exception {
        closeIntake(D1);

        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "PARTIAL")), 400, "VALIDATION_FAILED");
        assertProblem(postCloseRun("""
                {"bizDate": "%s", "basis": "EXECUTION", "scope": "PARTIAL", "portfolioIds": []}
                """.formatted(D1)), 400, "VALIDATION_FAILED");
        assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "FULL", PORTFOLIO_A)), 400, "VALIDATION_FAILED");
        assertNothingStarted(D1);
    }

    // openapi CloseRunRequest: required [bizDate, basis, scope], additionalProperties false
    @Test
    @DisplayName("필수 필드 누락·정의되지 않은 기준·모르는 속성은 400 VALIDATION_FAILED")
    void malformedRequestIsValidationFailure() throws Exception {
        closeIntake(D1);

        assertProblem(postCloseRun("{\"bizDate\": \"%s\", \"scope\": \"FULL\"}".formatted(D1)), 400,
                "VALIDATION_FAILED");
        assertProblem(postCloseRun("{\"bizDate\": \"%s\", \"basis\": \"TRADE\", \"scope\": \"FULL\"}".formatted(D1)),
                400, "VALIDATION_FAILED");
        assertProblem(postCloseRun(
                "{\"bizDate\": \"%s\", \"basis\": \"EXECUTION\", \"scope\": \"FULL\", \"force\": true}".formatted(D1)),
                400, "VALIDATION_FAILED");
        assertNothingStarted(D1);
    }

    @Test
    @DisplayName("없는 마감 실행 조회는 404 NOT_FOUND")
    void unknownCloseRunIs404() throws Exception {
        assertProblem(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/close-runs/{id}", 987_654_321L)), 404, "NOT_FOUND");
    }
}
