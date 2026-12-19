package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 사전점검 규칙과 사전점검 오류 API(J6 "사전점검", openapi GET /api/close-runs/{id}/precheck-errors).
 *
 * <p>체결 마감: PRICE_OUT_OF_RANGE(0 &lt; 단가 ≤ face_unit × 2), BOND_MATURED(trade_date ≥ 만기일),
 * SELL_EXCEEDS_AVAILABLE(AvailableQuantityIntegrationTest). 결제 마감: EXECUTION_NOT_POSTED(H1).
 * SETTLEMENT_BEFORE_TRADE는 DB CHECK ck_trade_dates(settlement_date ≥ trade_date)가 먼저 막아 거래를 만들 수 없으므로
 * 통합 테스트가 없다.
 */
@DisplayName("사전점검 규칙")
class PrecheckRulesIntegrationTest extends CloseIntegrationTestBase {

    /** ACTIVE 상태지만 만기일이 2026-01-02인 채권(상태 갱신 전). BOND_MATURED 점검용. */
    static final long BOND_DUE = 9_300_004L;
    static final long DIRECT_TRADE_1 = 9_400_101L;
    static final long DIRECT_TRADE_2 = 9_400_201L;

    private void insertBondDueOnD1() {
        jdbc.update("""
                INSERT INTO bond_instrument (bond_id, bond_code, bond_name, bond_type, issue_date, maturity_date,
                                             coupon_rate, coupon_frequency, face_unit, day_count_convention, status)
                VALUES (?, 'TB-E', '합성 고정금리채 E(만기 도래)', 'FIXED', DATE '2024-01-02', DATE '2026-01-02',
                        0.025, 2, ?, 'ACT_ACT_ICMA', 'ACTIVE')
                """, BOND_DUE, FACE_UNIT);
        jdbc.update("""
                INSERT INTO bond_coupon_schedule (bond_id, coupon_seq, period_start, period_end, payment_date,
                                                  coupon_rate, is_final)
                VALUES (?, 4, DATE '2025-07-02', DATE '2026-01-02', DATE '2026-01-02', 0.025, 'Y')
                """, BOND_DUE);
    }

    // J6, B8: PRICE_OUT_OF_RANGE 경계 (단가 ≤ face_unit × 2 = 20000.000은 통과)
    @Test
    @DisplayName("PRICE_OUT_OF_RANGE 경계: 단가 20000.000(= face_unit × 2)은 통과, 20000.001은 보류")
    void priceRangeBoundary() throws Exception {
        enterTrade("PX-A", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000L, "20000.000");
        long over = enterTrade("PX-B", PORTFOLIO_B, BOND_X, "BUY", D1, "T0", 10_000L, "20000.001");
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("COMPLETED");
        assertThat(portfolioResult(runId, PORTFOLIO_B).get("status")).isEqualTo("HELD");
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(over);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("PRICE_OUT_OF_RANGE");
        // 단가환산금액 = 1 × 20000.000 = 20,000
        assertThat(positions(EXECUTION)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 10_000L, 20_000L, "2026-01-02"));
    }

    // B8, J6 BOND_MATURED, openapi PrecheckError 정렬 (portfolioId, tradeId)
    @Test
    @DisplayName("BOND_MATURED와 PRICE_OUT_OF_RANGE가 함께 나오면 오류 API는 (portfolioId, tradeId) 순, 포트폴리오별 오류 수와 heldPortfolioCount 2")
    void bondMaturedAndErrorOrdering() throws Exception {
        insertBondDueOnD1();
        long aPrice = enterTrade("M-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000");
        long bPrice = enterTrade("M-B1", PORTFOLIO_B, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000");
        // 만기 도래 채권 거래는 API를 거치지 않고 넣는다(trade_date 2026-01-02 ≥ 만기일 2026-01-02)
        insertTradeRow(DIRECT_TRADE_1, "M-A2", PORTFOLIO_A, BOND_DUE, "BUY", "T0", "2026-01-02", 10_000_000L,
                "10000.000");
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(2);
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).extracting(e -> ((Number) e.get("portfolioId")).longValue() + "|"
                        + ((Number) e.get("tradeId")).longValue() + "|" + e.get("ruleName"))
                .containsExactly(
                        PORTFOLIO_A + "|" + aPrice + "|PRICE_OUT_OF_RANGE",
                        PORTFOLIO_A + "|" + DIRECT_TRADE_1 + "|BOND_MATURED",
                        PORTFOLIO_B + "|" + bPrice + "|PRICE_OUT_OF_RANGE");
        assertThat(((Number) portfolioResult(runId, PORTFOLIO_A).get("precheckErrorCount")).intValue()).isEqualTo(2);
        assertThat(((Number) portfolioResult(runId, PORTFOLIO_B).get("precheckErrorCount")).intValue()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM trade_posting")).isZero();
        assertThat(positions(EXECUTION)).isEmpty();
        assertThat(executionCloseStatus(D1)).isEqualTo("PARTIAL");
    }

    // H1 결제 마감 PRECHECK, J6 EXECUTION_NOT_POSTED
    @Test
    @DisplayName("EXECUTION_NOT_POSTED: 결제일이 D인데 체결 반영(ACTIVE)이 없는 거래가 있으면 결제 마감에서 그 포트폴리오만 보류, 결제 D는 PARTIAL")
    void executionNotPostedHoldsPortfolioInSettlementClose() throws Exception {
        enterTrade("E-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10050.000");
        enterIsolationTradesForB();
        closeExecutionDay(D1);
        // 체결 마감 뒤에 API를 거치지 않고 넣은 거래: 체결 반영이 없다
        insertTradeRow(DIRECT_TRADE_2, "E-A9", PORTFOLIO_A, BOND_X, "BUY", "T0", "2026-01-02", 5_000_000L,
                "10000.000");

        DocumentContext run = runClose(D1, SETTLEMENT);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(1);
        assertThat(settlementCloseStatus(D1)).isEqualTo("PARTIAL");
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("EXECUTION_NOT_POSTED");
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(DIRECT_TRADE_2);
        assertThat(((Number) errors.get(0).get("portfolioId")).longValue()).isEqualTo(PORTFOLIO_A);

        // A는 결제 반영 없음(E-A1 포함), B의 T0 거래 I-B2는 결제 반영
        assertThat(activePostingCount(tradeIdOf("E-A1"), SETTLEMENT)).isZero();
        assertThat(activePostingCount(DIRECT_TRADE_2, SETTLEMENT)).isZero();
        assertThat(positions(SETTLEMENT)).containsExactly(
                Row.of(PORTFOLIO_B, BOND_X, SETTLEMENT, 10_000_000L, 10_150_000L, "2026-01-02"));
        assertReconciliationPassed(D1, SETTLEMENT);
    }
}
