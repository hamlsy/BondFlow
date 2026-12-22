package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 매도 가능 수량 = 매도 결제일의 예상 결제 기준 잔고(I2, SELL_EXCEEDS_AVAILABLE). 손계산: golden-cases.md "G-AV".
 *
 * <pre>
 * 예상 결제잔고(t) = 결제 기준 POSITION
 *                 + Σ(결제 미반영 ACTIVE 매수 중 결제일 ≤ t)
 *                 − Σ(결제 미반영 ACTIVE 매도 중 결제일 ≤ t, 정렬상 앞선 매도와 이번 매도)
 * 매도 결제일 이후의 모든 미결제 결제일 t에서 ≥ 0이어야 통과
 * </pre>
 * 테스트 추가 요구(I2): G-AV-01~03, INV-17.
 */
@DisplayName("매도 가능 수량 G-AV, INV-17")
class AvailableQuantityIntegrationTest extends CloseIntegrationTestBase {

    // G-AV-01, I2 "어제 T+1로 산 채권(오늘 결제)을 오늘 T+0으로 판다"
    @Test
    @DisplayName("G-AV-01: D1 T+1 매수 10,000,000을 D2에 T+0으로 전량 매도하면 통과, 체결·결제 잔고 모두 0(취득일 NULL)")
    void sellT0OnSettlementDayOfT1Buy() throws Exception {
        enterTrade("AV1-B", PORTFOLIO_A, BOND_X, "BUY", D1, "T1", 10_000_000L, "10000.000");
        closeExecutionDay(D1);
        runCloseExpectCompleted(D1, SETTLEMENT);
        assertNoNegativePositions();

        enterTrade("AV1-S", PORTFOLIO_A, BOND_X, "SELL", D2, "T0", 10_000_000L, "10100.000");
        long run = closeExecutionDay(D2);
        assertThat(precheckErrors(run)).isEmpty();
        assertThat(positions(EXECUTION)).containsExactly(Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 0L, 0L, null));
        assertThat(asLong(activePosting("AV1-S", EXECUTION), "REALIZED_PNL")).isEqualTo(100_000L);
        assertNoNegativePositions();

        runCloseExpectCompleted(D2, SETTLEMENT);
        assertThat(positions(SETTLEMENT)).containsExactly(Row.of(PORTFOLIO_A, BOND_X, SETTLEMENT, 0L, 0L, null));
        assertReconciliationPassed(D2, EXECUTION);
        assertReconciliationPassed(D2, SETTLEMENT);
        assertNoNegativePositions();
    }

    // G-AV-02, INV-17 (매도 가능 수량 초과 매도는 보류)
    @Test
    @DisplayName("G-AV-02: 결제 전 같은 채권을 두 번 매도하면 두 번째 매도만 SELL_EXCEEDS_AVAILABLE, A 보류·잔고 그대로, B는 반영")
    void doubleSellBeforeSettlementIsHeld() throws Exception {
        enterTrade("AV2-B", PORTFOLIO_A, BOND_X, "BUY", D1, "T1", 10_000_000L, "10000.000");
        closeExecutionDay(D1);

        enterTrade("AV2-S2", PORTFOLIO_A, BOND_X, "SELL", D2, "T0", 10_000_000L, "10100.000");
        enterTrade("AV2-S1", PORTFOLIO_A, BOND_X, "SELL", D2, "T0", 10_000_000L, "10100.000");
        enterTrade("AV2-BB", PORTFOLIO_B, BOND_Y, "BUY", D2, "T0", 5_000_000L, "10000.000");
        closeIntake(D2);
        DocumentContext run = runClose(D2, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(1);
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("SELL_EXCEEDS_AVAILABLE");
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(tradeIdOf("AV2-S2"));
        assertThat(((Number) errors.get(0).get("portfolioId")).longValue()).isEqualTo(PORTFOLIO_A);
        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("HELD");

        assertThat(positions(EXECUTION)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 10_000_000L, 10_000_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-05"));
        assertThat(activePostingCount(tradeIdOf("AV2-S1"), EXECUTION)).isZero();
        assertReconciliationPassed(D2, EXECUTION);
        assertNoNegativePositions();
    }

    // G-AV-03 (통과): T+1 매도를 같은 날 T+0 매수로 메꾼다
    @Test
    @DisplayName("G-AV-03: 결제 잔고 10,000,000에서 T+0 매수 5,000,000 + T+1 매도 15,000,000은 D3 예상 결제잔고 0으로 통과, D3 결제 뒤 잔고 0")
    void t1SellCoveredByT0BuyPasses() throws Exception {
        enterTrade("AV3-0", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10000.000");
        closeExecutionDay(D1);
        runCloseExpectCompleted(D1, SETTLEMENT);

        enterTrade("AV3-S", PORTFOLIO_A, BOND_X, "SELL", D2, "T1", 15_000_000L, "10100.000");
        enterTrade("AV3-B", PORTFOLIO_A, BOND_X, "BUY", D2, "T0", 5_000_000L, "10000.000");
        long run = closeExecutionDay(D2);
        assertThat(precheckErrors(run)).isEmpty();
        // 체결 기준: AV3-B(취득일 2026-01-02 + floor(3 × 5/15) = 2026-01-03) 뒤 AV3-S 전량 매도 → 0, 매매손익 150,000
        assertThat(positions(EXECUTION)).containsExactly(Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 0L, 0L, null));
        assertThat(asLong(activePosting("AV3-S", EXECUTION), "AMOUNT_DELTA")).isEqualTo(-15_000_000L);
        assertThat(asLong(activePosting("AV3-S", EXECUTION), "REALIZED_PNL")).isEqualTo(150_000L);

        runCloseExpectCompleted(D2, SETTLEMENT);
        assertThat(positions(SETTLEMENT)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_X, SETTLEMENT, 15_000_000L, 15_000_000L, "2026-01-03"));
        assertNoNegativePositions();

        closeExecutionDay(D3);
        runCloseExpectCompleted(D3, SETTLEMENT);
        assertThat(positions(SETTLEMENT)).containsExactly(Row.of(PORTFOLIO_A, BOND_X, SETTLEMENT, 0L, 0L, null));
        assertReconciliationPassed(D3, SETTLEMENT);
        assertReconciliationPassed(D3, EXECUTION);
        assertNoNegativePositions();
    }

    // G-AV-03 (보류): 메꾸는 매수가 모자라면 D3 예상 결제잔고 −1,000,000
    @Test
    @DisplayName("G-AV-03b: T+0 매수가 4,000,000뿐이면 D3 예상 결제잔고 10 + 4 − 15 = −1(백만)이라 T+1 매도가 SELL_EXCEEDS_AVAILABLE로 보류")
    void t1SellNotFullyCoveredIsHeld() throws Exception {
        enterTrade("AV3-0", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10000.000");
        closeExecutionDay(D1);
        runCloseExpectCompleted(D1, SETTLEMENT);

        enterTrade("AV3-S", PORTFOLIO_A, BOND_X, "SELL", D2, "T1", 15_000_000L, "10100.000");
        enterTrade("AV3-B", PORTFOLIO_A, BOND_X, "BUY", D2, "T0", 4_000_000L, "10000.000");
        closeIntake(D2);
        DocumentContext run = runClose(D2, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("SELL_EXCEEDS_AVAILABLE");
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(tradeIdOf("AV3-S"));
        // A 전체 보류: 정상 매수 AV3-B도 반영하지 않는다
        assertThat(activePostingCount(tradeIdOf("AV3-B"), EXECUTION)).isZero();
        assertThat(positions(EXECUTION)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 10_000_000L, 10_000_000L, "2026-01-02"));
        assertNoNegativePositions();
    }

    // I2: 체결 기준 잔고가 아니라 결제 기준 예상 잔고로 본다 — 체결 잔고는 충분해도 결제일 기준으로 모자라면 보류
    @Test
    @DisplayName("I2: D1 T+1 매수(결제 D2)를 D1에 T+0으로 매도하면 D1 예상 결제잔고 −10,000,000이라 SELL_EXCEEDS_AVAILABLE")
    void sameDayT0SellOfT1BuyIsHeld() throws Exception {
        enterTrade("AV4-B", PORTFOLIO_A, BOND_X, "BUY", D1, "T1", 10_000_000L, "10000.000");
        enterTrade("AV4-S", PORTFOLIO_A, BOND_X, "SELL", D1, "T0", 10_000_000L, "10100.000");
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).extracting(e -> e.get("ruleName")).containsExactly("SELL_EXCEEDS_AVAILABLE");
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(tradeIdOf("AV4-S"));
        assertThat(positions(EXECUTION)).isEmpty();
        assertNoNegativePositions();
    }

    // J7 (반영 순서 점검): I2 공식은 통과하지만 정렬 순서대로 반영하면 체결 기준 잔고가 음수가 되는 매도
    @Test
    @DisplayName("J7: 같은 날 매도(J7-1S)가 메꾸는 매수(J7-2B)보다 정렬상 앞서면 I2는 통과해도 SELL_EXCEEDS_AVAILABLE(detail에 in posting order), A 보류·반영 0, B는 반영")
    void sellBeforeCoveringBuyInPostingOrderIsHeld() throws Exception {
        // I2: 예상 결제잔고(D1) = 0 + 10,000,000 − 10,000,000 = 0 → 통과. 정렬 순서 반영: 체결 잔고 0 − 10,000,000 = −10,000,000 → 보류
        enterTrade("J7-2B", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10000.000");
        enterTrade("J7-1S", PORTFOLIO_A, BOND_X, "SELL", D1, "T0", 10_000_000L, "10100.000");
        enterTrade("J7-B9", PORTFOLIO_B, BOND_Y, "BUY", D1, "T0", 5_000_000L, "10000.000");
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(1);
        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("HELD");
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("SELL_EXCEEDS_AVAILABLE");
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(tradeIdOf("J7-1S"));
        assertThat(((Number) errors.get(0).get("portfolioId")).longValue()).isEqualTo(PORTFOLIO_A);
        assertThat((String) errors.get(0).get("detail")).contains("in posting order");

        assertThat(activePostingCount(tradeIdOf("J7-1S"), EXECUTION)).isZero();
        assertThat(activePostingCount(tradeIdOf("J7-2B"), EXECUTION)).isZero();
        assertThat(positions(EXECUTION, PORTFOLIO_A)).isEmpty();
        assertThat(positions(EXECUTION)).containsExactly(
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02"));
        assertReconciliationPassed(D1, EXECUTION);
        assertNoNegativePositions();
    }

    // 리뷰 차단 6, J7: 오류는 보류 원인인 매도에만 남기고 매수에는 남기지 않는다. 한 거래에 오류 행은 1개
    @Test
    @DisplayName("J7: 잔고 0에서 SELL 1,000,000(J6-1S) → BUY 500,000(J6-2B) 순이면 SELL_EXCEEDS_AVAILABLE은 매도 1건뿐, 매수에는 오류 없음")
    void j7RecordsErrorOnlyOnSell() throws Exception {
        // I2: 0 + 500,000 − 1,000,000 = −500,000, 정렬 순서 모의: 0 − 1,000,000 = −1,000,000. 둘 다 매도 J6-1S의 위반
        enterTrade("J6-2B", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 500_000L, "10000.000");
        enterTrade("J6-1S", PORTFOLIO_A, BOND_X, "SELL", D1, "T0", 1_000_000L, "10100.000");
        closeIntake(D1);
        long runId = ((Number) runClose(D1, EXECUTION).read("$.closeRunId")).longValue();

        assertThat(count("SELECT COUNT(*) FROM precheck_error WHERE close_execution_id = ?", runId)).isEqualTo(1);
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("SELL_EXCEEDS_AVAILABLE");
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(tradeIdOf("J6-1S"));
        assertThat(count("SELECT COUNT(*) FROM precheck_error WHERE trade_id = ?", tradeIdOf("J6-2B"))).isZero();
        assertThat(((Number) portfolioResult(runId, PORTFOLIO_A).get("precheckErrorCount")).intValue()).isEqualTo(1);
        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("HELD");
        assertThat(count("SELECT COUNT(*) FROM trade_posting")).isZero();
        assertNoNegativePositions();
    }
}
