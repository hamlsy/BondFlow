package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 롤백과 재실행(S-RB-01). 손계산: docs/conventions/golden-cases.md "S-RB-01".
 *
 * <p>근거: A2(반영 행 ROLLED_BACK, 스냅샷 삭제, 입력 플래그 CLOSED 유지), H3(롤백 단위 (업무일, 기준), LATER_DAY_CLOSED),
 * H2(결제 D → 체결 D 역순), B9(재실행 = 롤백 후 새 마감 실행), openapi POST /api/close-runs/{id}/rollback.
 * 필수 테스트 4: INV-04(재실행 중복 0), INV-05(롤백 후 해시 = 마감 전 해시). INV-15, INV-16.
 */
@DisplayName("롤백·재실행 S-RB-01")
class CloseRollbackIntegrationTest extends CloseIntegrationTestBase {

    /** D1 거래: R-1 A X BUY T0 30,000,000 @10050, R-2 B Y BUY T1 5,000,000 @10000. */
    private void enterDay1() throws Exception {
        enterTrade("R-2", PORTFOLIO_B, BOND_Y, "BUY", D1, "T1", 5_000_000L, "10000.000");
        enterTrade("R-1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 30_000_000L, "10050.000");
    }

    /** D2 거래: R-3 A X SELL T0 10,000,000 @10100, R-4 A X BUY T0 20,000,000 @9876.543. */
    private void enterDay2() throws Exception {
        enterTrade("R-4", PORTFOLIO_A, BOND_X, "BUY", D2, "T0", 20_000_000L, "9876.543");
        enterTrade("R-3", PORTFOLIO_A, BOND_X, "SELL", D2, "T0", 10_000_000L, "10100.000");
    }

    static List<Row> day1Rows() {
        return List.of(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 30_000_000L, 30_150_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02"));
    }

    /** R-3 매도 장부 감소분 10,050,000, R-4 매수 뒤 취득일 2026-01-02 + floor(3 × 20/40) = 2026-01-03. */
    static List<Row> day2Rows() {
        return List.of(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 40_000_000L, 39_853_086L, "2026-01-03"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02"));
    }

    private int rollbackAuditCount() {
        return count("SELECT COUNT(*) FROM change_audit WHERE action = 'ROLLBACK'");
    }

    // 필수 테스트 4, INV-05, A2
    @Test
    @DisplayName("INV-05: 체결 D2 롤백 뒤 상태 해시 = 마감 전 해시, 반영 행 ROLLED_BACK(rolled_back_by), 스냅샷 삭제, NOT_STARTED, 입력 CLOSED 유지, 감사 ROLLBACK")
    void rollbackRestoresPreCloseState() throws Exception {
        enterDay1();
        long runD1 = closeExecutionDay(D1);
        enterDay2();
        closeIntake(D2);

        String before = stateHash(EXECUTION, D2);
        assertThat(before).isEqualTo(ExpectedStateHash.of(day1Rows()));

        long runD2 = runCloseExpectCompleted(D2, EXECUTION);
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(day2Rows());
        assertThat(stateHash(EXECUTION, D2)).isEqualTo(ExpectedStateHash.of(day2Rows())).isNotEqualTo(before);
        assertThat(activePosting("R-3", EXECUTION).get("REALIZED_PNL")).isNotNull();
        assertThat(asLong(activePosting("R-3", EXECUTION), "AMOUNT_DELTA")).isEqualTo(-10_050_000L);
        assertThat(asLong(activePosting("R-3", EXECUTION), "REALIZED_PNL")).isEqualTo(50_000L);

        rollback(runD2, "D2 체결 정정")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bizDate").value(D2))
                .andExpect(jsonPath("$.executionCloseStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.settlementCloseStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.intakeStatus").value("CLOSED"));

        // 상태 해시와 잔고가 마감 전으로 돌아간다
        assertThat(stateHash(EXECUTION, D2)).isEqualTo(before);
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(day1Rows());
        assertThat(holdingSummary(BOND_X, EXECUTION)).isEqualTo(30_000_000L);
        assertThat(holdingSummary(BOND_Y, EXECUTION)).isEqualTo(5_000_000L);

        // 반영 행은 지우지 않고 ROLLED_BACK, rolled_back_by = 롤백한 마감 실행
        assertThat(count("""
                SELECT COUNT(*) FROM trade_posting
                 WHERE biz_date = DATE '2026-01-05' AND posting_status = 'ROLLED_BACK' AND rolled_back_by = ?
                """, runD2)).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE biz_date = DATE '2026-01-05' AND posting_status = 'ACTIVE'"))
                .isZero();
        // D1 반영은 그대로
        assertThat(count("""
                SELECT COUNT(*) FROM trade_posting
                 WHERE biz_date = DATE '2026-01-02' AND posting_status = 'ACTIVE' AND close_execution_id = ?
                """, runD1)).isEqualTo(2);

        // 스냅샷: D2는 삭제, D1은 유지
        assertThat(snapshots(D2, EXECUTION)).isEmpty();
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(day1Rows());

        // 업무일 상태와 감사
        assertThat(executionCloseStatus(D2)).isEqualTo("NOT_STARTED");
        assertThat(businessDayRow(D2).get("INTAKE_STATUS")).isEqualTo("CLOSED");
        assertThat(count("SELECT COUNT(*) FROM change_audit WHERE action = 'ROLLBACK' AND reason = 'D2 체결 정정'"))
                .isEqualTo(1);

        assertReconciliationPassed(D2, EXECUTION);
        assertReconciliationPassed(D1, EXECUTION);
    }

    // 필수 테스트 4, INV-04, B9(재실행), J6(멱등 반영)
    @Test
    @DisplayName("INV-04: 롤백 뒤 재마감하면 ACTIVE 반영이 거래당 기준별 1행, 상태 해시는 첫 마감과 같고 ROLLED_BACK 행은 남는다")
    void rerunAfterRollbackHasNoDuplicates() throws Exception {
        enterDay1();
        closeExecutionDay(D1);
        enterDay2();
        long firstRun = closeExecutionDay(D2);
        String firstHash = stateHash(EXECUTION, D2);

        rollback(firstRun, "재실행").andExpect(status().isOk());
        // 입력 플래그는 CLOSED로 남아 있으므로 바로 다시 시작할 수 있다
        long secondRun = runCloseExpectCompleted(D2, EXECUTION);

        assertThat(secondRun).isNotEqualTo(firstRun);
        assertThat(stateHash(EXECUTION, D2)).isEqualTo(firstHash);
        assertThat((String) getJson("/api/close-runs/{id}", secondRun).read("$.stateHash")).isEqualTo(firstHash);
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(day2Rows());
        for (String ref : List.of("R-1", "R-2", "R-3", "R-4")) {
            assertThat(activePostingCount(tradeIdOf(ref), EXECUTION)).as(ref).isEqualTo(1);
        }
        assertThat(duplicateActivePostingKeys()).isZero();
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE posting_status = 'ROLLED_BACK'")).isEqualTo(2);
        assertThat(asLong(activePosting("R-3", EXECUTION), "CLOSE_EXECUTION_ID")).isEqualTo(secondRun);
        assertThat(snapshots(D2, EXECUTION)).containsExactlyElementsOf(day2Rows());
        assertReconciliationPassed(D2, EXECUTION);
    }

    // INV-05: 첫 영업일 롤백은 빈 잔고로 돌아간다 (openapi: 직전 스냅샷이 없으면 빈 잔고)
    @Test
    @DisplayName("INV-05: 첫 영업일 체결 마감을 롤백하면 그 기준 잔고가 비고 해시는 빈 입력의 SHA-256")
    void rollbackFirstDayEmptiesPositions() throws Exception {
        enterDay1();
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(ExpectedStateHash.EMPTY);
        long run = closeExecutionDay(D1);

        rollback(run, "첫날 정정").andExpect(status().isOk());

        assertThat(stateHash(EXECUTION, D1)).isEqualTo(ExpectedStateHash.EMPTY);
        assertThat(positions(EXECUTION)).isEmpty();
        assertThat(holdingSummary(BOND_X, EXECUTION)).isZero();
        assertThat(holdingSummary(BOND_Y, EXECUTION)).isZero();
        assertThat(snapshots(D1, EXECUTION)).isEmpty();
        assertReconciliationPassed(D1, EXECUTION);
    }

    // openapi rollback 422 REASON_REQUIRED (RollbackRequest.reason 필수)
    @Test
    @DisplayName("사유가 없거나 공백이면 422 REASON_REQUIRED, 상태·반영·감사 변화 없음")
    void reasonIsRequired() throws Exception {
        enterDay1();
        long run = closeExecutionDay(D1);
        String hash = stateHash(EXECUTION, D1);

        assertProblem(rollback(run, null), 422, "REASON_REQUIRED");
        assertProblem(rollback(run, "   "), 422, "REASON_REQUIRED");

        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(hash);
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE posting_status = 'ROLLED_BACK'")).isZero();
        assertThat(rollbackAuditCount()).isZero();
    }

    // openapi rollback 409 NOTHING_TO_ROLLBACK
    @Test
    @DisplayName("이미 롤백해 NOT_STARTED인 날을 다시 롤백하면 409 NOTHING_TO_ROLLBACK")
    void nothingToRollback() throws Exception {
        enterDay1();
        long run = closeExecutionDay(D1);
        rollback(run, "1차").andExpect(status().isOk());
        int audits = rollbackAuditCount();

        assertProblem(rollback(run, "2차"), 409, "NOTHING_TO_ROLLBACK");
        assertThat(rollbackAuditCount()).isEqualTo(audits);
    }

    // H3, INV-16
    @Test
    @DisplayName("INV-16: 같은 기준의 뒤 날(D2)이 COMPLETED면 D1 롤백은 409 LATER_DAY_CLOSED, 상태·반영·해시·감사 변화 없음. D2부터 하루씩 롤백하면 된다")
    void laterDayClosedBlocksRollback() throws Exception {
        enterDay1();
        long runD1 = closeExecutionDay(D1);
        enterDay2();
        long runD2 = closeExecutionDay(D2);
        String hash = stateHash(EXECUTION, D2);
        int postings = count("SELECT COUNT(*) FROM trade_posting WHERE posting_status = 'ACTIVE'");

        assertProblem(rollback(runD1, "앞날 롤백"), 409, "LATER_DAY_CLOSED");

        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D2)).isEqualTo("COMPLETED");
        assertThat(stateHash(EXECUTION, D2)).isEqualTo(hash);
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE posting_status = 'ACTIVE'")).isEqualTo(postings);
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(day1Rows());
        assertThat(rollbackAuditCount()).isZero();

        rollback(runD2, "뒤 날 먼저").andExpect(status().isOk());
        rollback(runD1, "그다음 앞날").andExpect(status().isOk());
        assertThat(positions(EXECUTION)).isEmpty();
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(ExpectedStateHash.EMPTY);
    }

    // H3, INV-16: 뒤 날이 PARTIAL(보류)이어도 거부
    @Test
    @DisplayName("INV-16: 뒤 날(D2)이 PARTIAL이어도 D1 롤백은 409 LATER_DAY_CLOSED")
    void laterDayPartialBlocksRollback() throws Exception {
        enterDay1();
        long runD1 = closeExecutionDay(D1);
        enterTrade("R-9", PORTFOLIO_A, BOND_X, "BUY", D2, "T0", 10_000_000L, "25000.000"); // PRICE_OUT_OF_RANGE
        closeIntake(D2);
        assertThat((String) runClose(D2, EXECUTION).read("$.status")).isEqualTo("PARTIAL");

        assertProblem(rollback(runD1, "앞날 롤백"), 409, "LATER_DAY_CLOSED");
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D2)).isEqualTo("PARTIAL");
    }

    // H2, H3, INV-15 (결제 D가 NOT_STARTED가 아니면 체결 D 롤백 거부)
    @Test
    @DisplayName("INV-15: 결제 D1이 COMPLETED면 체결 D1 롤백은 409 SETTLEMENT_CLOSE_EXISTS. 결제 D1 → 체결 D1 순으로 롤백하면 된다")
    void settlementCloseBlocksExecutionRollback() throws Exception {
        enterDay1();
        long execRun = closeExecutionDay(D1);
        long settleRun = runCloseExpectCompleted(D1, SETTLEMENT);
        String execHash = stateHash(EXECUTION, D1);

        assertProblem(rollback(execRun, "순서 위반"), 409, "SETTLEMENT_CLOSE_EXISTS");
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(settlementCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(execHash);
        assertThat(rollbackAuditCount()).isZero();

        rollback(settleRun, "결제 먼저")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlementCloseStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.executionCloseStatus").value("COMPLETED"));
        // 결제 기준만 되돌아가고 체결 기준은 그대로
        assertThat(positions(SETTLEMENT)).isEmpty();
        assertThat(stateHash(SETTLEMENT, D1)).isEqualTo(ExpectedStateHash.EMPTY);
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(execHash);
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE basis = 'EXECUTION' AND posting_status = 'ACTIVE'"))
                .isEqualTo(2);

        rollback(execRun, "그다음 체결").andExpect(status().isOk());
        assertThat(executionCloseStatus(D1)).isEqualTo("NOT_STARTED");
        assertThat(positions(EXECUTION)).isEmpty();
    }

    // openapi rollback 409 NOT_LATEST_CLOSE_RUN, "그날 그 기준의 모든 마감 실행을 함께 되돌린다"
    @Test
    @DisplayName("부분 재마감이 있는 날: 앞 마감 실행 ID로 롤백하면 409 NOT_LATEST_CLOSE_RUN, 최근 ID로 롤백하면 두 실행의 반영이 모두 ROLLED_BACK")
    void rollbackMustUseLatestRunAndCoversAllRunsOfDay() throws Exception {
        long badTrade = enterTrade("L-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000");
        enterIsolationTradesForB();
        closeIntake(D1);
        long firstRun = ((Number) runClose(D1, EXECUTION).read("$.closeRunId")).longValue();
        assertThat(executionCloseStatus(D1)).isEqualTo("PARTIAL");

        cancelTrade(badTrade, "단가 오입력").andExpect(status().isOk());
        enterTrade(tradeRequestJson("L-A1R", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10050.000",
                "단가 정정 재입력"));
        com.jayway.jsonpath.DocumentContext partial = runPartialClose(D1, EXECUTION, PORTFOLIO_A);
        assertThat((String) partial.read("$.status")).isEqualTo("COMPLETED");
        long secondRun = ((Number) partial.read("$.closeRunId")).longValue();
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");

        assertProblem(rollback(firstRun, "앞 실행"), 409, "NOT_LATEST_CLOSE_RUN");
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");

        rollback(secondRun, "날 전체").andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE posting_status = 'ACTIVE'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE posting_status = 'ROLLED_BACK' AND rolled_back_by = ?",
                secondRun)).isEqualTo(3);
        assertThat(positions(EXECUTION)).isEmpty();
        assertThat(snapshots(D1, EXECUTION)).isEmpty();
        assertThat(executionCloseStatus(D1)).isEqualTo("NOT_STARTED");

        // 롤백 뒤 FULL 재마감: 취소한 거래는 빠지고 거래당 ACTIVE 1행
        runCloseExpectCompleted(D1, EXECUTION);
        assertThat(activePostingCount(badTrade, EXECUTION)).isZero();
        assertThat(activePostingCount(tradeIdOf("L-A1R"), EXECUTION)).isEqualTo(1);
        assertThat(activePostingCount(tradeIdOf("I-B1"), EXECUTION)).isEqualTo(1);
        assertThat(activePostingCount(tradeIdOf("I-B2"), EXECUTION)).isEqualTo(1);
        assertThat(duplicateActivePostingKeys()).isZero();
        assertReconciliationPassed(D1, EXECUTION);
    }

    @Test
    @DisplayName("없는 마감 실행 롤백은 404 NOT_FOUND")
    void unknownRunIs404() throws Exception {
        assertProblem(rollback(987_654_321L, "없음"), 404, "NOT_FOUND");
    }
}
