package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 포트폴리오 격리(사전점검 보류)와 O1 정정 후 부분 재마감(S-ISO). 손계산: docs/conventions/golden-cases.md "S-ISO".
 *
 * <p>근거: B8·J6(오류가 하나라도 있는 포트폴리오는 HELD, 그 포트폴리오의 반영을 모두 건너뜀), H5·J6(O1 정정 예외),
 * J6(업무일 상태 PARTIAL → 부분 재마감으로 COMPLETED). 필수 테스트 5: INV-06. O1: INV-11.
 */
@DisplayName("포트폴리오 격리(보류)와 부분 재마감 S-ISO")
class PortfolioIsolationIntegrationTest extends CloseIntegrationTestBase {

    /** A의 거래: I-A1은 단가 25000.000 > face_unit × 2 = 20000 → PRICE_OUT_OF_RANGE, I-A2는 정상. */
    private long enterHeldTradesForA() throws Exception {
        long bad = enterTrade("I-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000");
        enterTrade("I-A2", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 5_000_000L, "10000.000");
        return bad;
    }

    /** trade_ref → "quantity_delta|amount_delta|realized_pnl" (그 포트폴리오, 그 기준 ACTIVE 반영). */
    private Map<String, String> postingsOf(long portfolioId, String basis) {
        Map<String, String> result = new TreeMap<>();
        jdbc.query("""
                SELECT t.trade_ref, tp.quantity_delta, tp.amount_delta, tp.realized_pnl
                  FROM trade_posting tp JOIN trade_intake t ON t.trade_id = tp.trade_id
                 WHERE t.portfolio_id = ? AND tp.basis = ? AND tp.posting_status = 'ACTIVE'
                """, rs -> {
            result.put(rs.getString(1), rs.getLong(2) + "|" + rs.getLong(3) + "|" + rs.getString(4));
        }, portfolioId, basis);
        return result;
    }

    // 필수 테스트 5, INV-06 (HELD)
    @Test
    @DisplayName("INV-06: 사전점검으로 보류된 A가 있어도 B의 반영·잔고·포트폴리오 해시는 A 없이 마감한 결과와 같고, 업무일 PARTIAL·heldPortfolioCount 1")
    void heldPortfolioDoesNotAffectOthers() throws Exception {
        // 1) A 없이 마감한 결과
        enterIsolationTradesForB();
        closeIntake(D1);
        long baselineRun = runCloseExpectCompleted(D1, EXECUTION);
        List<Row> baselineRows = positions(EXECUTION, PORTFOLIO_B);
        Map<String, String> baselinePostings = postingsOf(PORTFOLIO_B, EXECUTION);
        Object baselineHash = portfolioResult(baselineRun, PORTFOLIO_B).get("stateHash");
        assertThat(baselineRows).containsExactlyElementsOf(isolationBExecutionRows());
        assertThat(baselineHash).isEqualTo(H_B_EXEC);
        assertThat(baselinePostings).containsExactly(
                Map.entry("I-B1", "5000000|5000000|null"),
                Map.entry("I-B2", "10000000|10150000|null"));

        // 2) 같은 B 거래 + 보류될 A 거래로 처음부터 다시
        resetDatabase();
        long badTrade = enterHeldTradesForA();
        enterIsolationTradesForB();
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(1);
        assertThat(((Number) run.read("$.processedCount")).longValue()).isEqualTo(2L);
        assertThat(executionCloseStatus(D1)).isEqualTo("PARTIAL");

        // A: HELD, 오류 1건(I-A1만), 정상 거래 I-A2도 반영하지 않음
        Map<String, Object> a = portfolioResult(runId, PORTFOLIO_A);
        assertThat(a.get("status")).isEqualTo("HELD");
        assertThat(((Number) a.get("precheckErrorCount")).intValue()).isEqualTo(1);
        assertThat(((Number) a.get("processedCount")).longValue()).isZero();
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(((Number) errors.get(0).get("portfolioId")).longValue()).isEqualTo(PORTFOLIO_A);
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(badTrade);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("PRICE_OUT_OF_RANGE");
        assertThat(errors.get(0).get("detectedAt")).isNotNull();
        assertThat(postingsOf(PORTFOLIO_A, EXECUTION)).isEmpty();
        assertThat(positions(EXECUTION, PORTFOLIO_A)).isEmpty();

        // B: A 없이 마감한 결과와 같다
        Map<String, Object> b = portfolioResult(runId, PORTFOLIO_B);
        assertThat(b.get("status")).isEqualTo("COMPLETED");
        assertThat(b.get("stateHash")).isEqualTo(baselineHash);
        assertThat(positions(EXECUTION, PORTFOLIO_B)).containsExactlyElementsOf(baselineRows);
        assertThat(postingsOf(PORTFOLIO_B, EXECUTION)).isEqualTo(baselinePostings);
        assertThat(holdingSummary(BOND_X, EXECUTION)).isEqualTo(10_000_000L);
        assertThat(holdingSummary(BOND_Y, EXECUTION)).isEqualTo(5_000_000L);

        // 스냅샷은 COMPLETED 포트폴리오(B)만 (J6)
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(baselineRows);
        assertReconciliationPassed(D1, EXECUTION);
        assertNoNegativePositions();
    }

    // O1, INV-11, H5, J6 (O1 정정 예외)
    @Test
    @DisplayName("INV-11: 보류된 A만 정정(사유 필수 취소·재입력)하고 PARTIAL [A]로 재마감하면 업무일 COMPLETED, 스냅샷에 A·B 모두, 대사 통과. B 거래 취소는 여전히 CANCEL_AFTER_CLOSE")
    void partialRecloseAfterCorrection() throws Exception {
        long badTrade = enterHeldTradesForA();
        enterIsolationTradesForB();
        closeIntake(D1);
        long firstRun = ((Number) runClose(D1, EXECUTION).read("$.closeRunId")).longValue();
        assertThat(executionCloseStatus(D1)).isEqualTo("PARTIAL");
        int auditsBefore = count("SELECT COUNT(*) FROM change_audit");

        // COMPLETED 포트폴리오 B의 거래는 취소할 수 없다
        assertProblem(cancelTrade(tradeIdOf("I-B1"), "B 정정 시도"), 409, "CANCEL_AFTER_CLOSE");
        // B는 보류가 아니므로 입력 마감 뒤 재입력도 안 된다
        assertProblem(postTradeRequest(tradeRequestJson("I-B3", PORTFOLIO_B, BOND_X, "BUY", D1, "T0", 10_000L,
                "10000.000", "B 재입력 시도")), 409, "INTAKE_CLOSED");
        // 보류 정정은 사유 필수
        assertProblem(cancelTrade(badTrade, null), 422, "REASON_REQUIRED");
        assertProblem(postTradeRequest(tradeRequestJson("I-A1R", PORTFOLIO_A, BOND_X, "BUY", D1, "T0",
                10_000_000L, "10050.000", null)), 422, "REASON_REQUIRED");
        assertThat(count("SELECT COUNT(*) FROM change_audit")).isEqualTo(auditsBefore);

        // 사유를 주면 입력 마감(CLOSED) 상태에서도 취소·재입력된다
        cancelTrade(badTrade, "단가 오입력 취소").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        long fixed = enterTrade(tradeRequestJson("I-A1R", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L,
                "10050.000", "단가 정정 재입력"));
        assertThat(count("SELECT COUNT(*) FROM change_audit WHERE action = 'CANCEL' AND reason = '단가 오입력 취소'"))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM change_audit WHERE action = 'CREATE' AND reason = '단가 정정 재입력'"))
                .isEqualTo(1);
        assertThat(businessDayRow(D1).get("INTAKE_STATUS")).isEqualTo("CLOSED");

        // PARTIAL [A]
        DocumentContext partial = runPartialClose(D1, EXECUTION, PORTFOLIO_A);
        long partialRun = ((Number) partial.read("$.closeRunId")).longValue();
        assertThat(partialRun).isNotEqualTo(firstRun);
        assertThat((String) partial.read("$.scope")).isEqualTo("PARTIAL");
        assertThat((String) partial.read("$.status")).isEqualTo("COMPLETED");
        assertThat(((Number) partial.read("$.processedCount")).longValue()).isEqualTo(2L);
        assertThat(((Number) partial.read("$.heldPortfolioCount")).intValue()).isZero();
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(portfolioResult(partialRun, PORTFOLIO_A).get("status")).isEqualTo("COMPLETED");

        // A: I-A1R(+10,000,000 / +10,050,000), I-A2(+5,000,000 / +5,000,000), 취소한 I-A1은 반영 없음
        assertThat(activePostingCount(badTrade, EXECUTION)).isZero();
        assertThat(activePostingCount(fixed, EXECUTION)).isEqualTo(1);
        assertThat(asLong(activePosting("I-A1R", EXECUTION), "CLOSE_EXECUTION_ID")).isEqualTo(partialRun);
        assertThat(asLong(activePosting("I-B1", EXECUTION), "CLOSE_EXECUTION_ID")).isEqualTo(firstRun);
        List<Row> expected = List.of(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 15_000_000L, 15_050_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_X, EXECUTION, 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02"));
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(expected);
        assertThat(holdingSummary(BOND_X, EXECUTION)).isEqualTo(25_000_000L);

        // 스냅샷: 부분 재마감은 새로 완료된 A만 추가, B 행은 첫 실행 것 그대로
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(expected);
        assertThat(count("SELECT COUNT(*) FROM position_day_snapshot WHERE portfolio_id = ? AND close_execution_id = ?",
                PORTFOLIO_A, partialRun)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM position_day_snapshot WHERE portfolio_id = ? AND close_execution_id = ?",
                PORTFOLIO_B, firstRun)).isEqualTo(2);

        assertThat(assertReconciliationPassed(D1, EXECUTION)).isEqualTo(ExpectedStateHash.of(expected));
        assertThat(duplicateActivePostingKeys()).isZero();

        // 업무일이 COMPLETED가 되면 다음 날 체결 마감과 결제 마감 D1을 시작할 수 있다
        runCloseExpectCompleted(D1, SETTLEMENT);
        assertThat(activePostingCount(badTrade, SETTLEMENT)).isZero();
        assertThat(activePostingCount(fixed, SETTLEMENT)).isEqualTo(1);
        assertReconciliationPassed(D1, SETTLEMENT);
        assertNoNegativePositions();
    }

    // H5: 마감 전(보류 아님)이면 O1 예외가 적용되지 않는다 — 1주차 규칙 그대로
    @Test
    @DisplayName("체결 마감 전 입력 마감(CLOSED)만 된 날은 사유가 있어도 취소 409 INTAKE_CLOSED (O1은 보류 포트폴리오만)")
    void o1DoesNotApplyBeforeClose() throws Exception {
        long trade = enterTrade("I-X1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10000.000");
        closeIntake(D1);

        assertProblem(cancelTrade(trade, "마감 전 정정"), 409, "INTAKE_CLOSED");
    }
}
