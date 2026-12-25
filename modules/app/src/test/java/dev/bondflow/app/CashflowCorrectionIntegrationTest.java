package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 3주차 리뷰 추가분: K7(이자기간 없는 거래), AMOUNT_OVERFLOW 뒤 O1 정정, 만기 지급일 보류 뒤 상환 채움.
 * 손계산: docs/conventions/golden-cases.md "S-CF-06" ~ "S-CF-08".
 *
 * <p>근거: K7·K6(그 포트폴리오만 FAILED, 새 규칙 이름 없음, 규칙 위반이 있으면 HELD 우선, 정정은 O1),
 * H5·O1(HELD·FAILED 포트폴리오의 그날 거래 취소·재입력, 사유 필수), K1·K4(상환), B6(이표 기준수량), INV-11.
 */
@DisplayName("현금흐름 정정 S-CF-06~08 (K7, AMOUNT_OVERFLOW, 지급일 보류)")
class CashflowCorrectionIntegrationTest extends CashflowIntegrationTestBase {

    /** 이표채 P: 발행 2026-01-05, 첫 이자기간 2026-01-05 ~ 2026-07-05. D1(01-02) 결제는 속한 기간이 없다. */
    static final long BOND_P = 9_300_015L;
    /** 할인채 ZP: 발행 2026-01-05, 기간 2026-01-05 ~ 2027-01-05. D1 결제는 기간 밖이지만 할인채라 K7 제외. */
    static final long BOND_ZP = 9_300_016L;

    @BeforeEach
    void insertPreIssueBonds() {
        insertBond(BOND_P, "TB-P", "합성 고정금리채 P(발행 전 결제)", "FIXED", "2026-01-05", "2027-01-05", "0.030", 2);
        insertSchedule(BOND_P, 1, "2026-01-05", "2026-07-05", "2026-07-06", "0.030", "N");
        insertSchedule(BOND_P, 2, "2026-07-05", "2027-01-05", "2027-01-05", "0.030", "Y");
        insertBond(BOND_ZP, "TB-ZP", "합성 할인채 ZP(발행 전 결제)", "ZERO", "2026-01-05", "2027-01-05", "0", 0);
        insertSchedule(BOND_ZP, 1, "2026-01-05", "2027-01-05", "2027-01-05", "0", "Y");
    }

    private static long runId(DocumentContext run) {
        return ((Number) run.read("$.closeRunId")).longValue();
    }

    private static List<Row> join(List<Row> a, List<Row> b) {
        List<Row> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    // ---------------- S-CF-06 K7 ----------------

    // K7, INV-11, O1
    @Test
    @DisplayName("S-CF-06 K7: 결제일 01-02가 어느 이자기간에도 속하지 않는 이표채 매수(발행 전 결제)는 A만 FAILED(COUPON_PERIOD_MISSING), 사전점검 오류 행 없음, B 정상. 사유와 함께 취소 → PARTIAL [A] COMPLETED → 업무일 COMPLETED → 결제 마감 COMPLETED")
    void couponPeriodMissingFailsOnlyThatPortfolio() throws Exception {
        long bad = enterTrade("K7-A", PORTFOLIO_A, BOND_P, "BUY", D1, "T0", 1_000_000L, "10000.000");
        enterIsolationTradesForB();
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = runId(run);

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(1);
        Map<String, Object> a = portfolioResult(runId, PORTFOLIO_A);
        assertThat(a.get("status")).isEqualTo("FAILED");
        assertThat((String) a.get("holdReason")).contains("COUPON_PERIOD_MISSING");
        assertThat(precheckErrors(runId)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM precheck_error")).isZero();
        assertThat(positions(EXECUTION, PORTFOLIO_A)).isEmpty();
        assertThat(portfolioResult(runId, PORTFOLIO_B).get("status")).isEqualTo("COMPLETED");
        assertThat(portfolioResult(runId, PORTFOLIO_B).get("stateHash")).isEqualTo(H_B_EXEC);
        assertThat(positions(EXECUTION, PORTFOLIO_B)).containsExactlyElementsOf(isolationBExecutionRows());
        assertReconciliationPassed(D1, EXECUTION);

        // O1 정정: 사유와 함께 취소 → A만 부분 재마감
        cancelTrade(bad, "발행 전 결제 거래 정정").andExpect(status().isOk());
        DocumentContext partial = runPartialClose(D1, EXECUTION, PORTFOLIO_A);
        assertThat((String) partial.read("$.status")).isEqualTo("COMPLETED");
        assertThat(portfolioResult(runId(partial), PORTFOLIO_A).get("status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(isolationBExecutionRows());
        assertThat(assertReconciliationPassed(D1, EXECUTION))
                .isEqualTo(ExpectedStateHash.of(isolationBExecutionRows()));

        // 결제 마감 D1: B·X(T0)만 결제, B·Y는 T1
        runCloseExpectCompleted(D1, SETTLEMENT);
        assertThat(settlementCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(positions(SETTLEMENT)).containsExactly(
                Row.of(PORTFOLIO_B, BOND_X, SETTLEMENT, 10_000_000L, 10_150_000L, "2026-01-02"));
        assertReconciliationPassed(D1, SETTLEMENT);
    }

    // K7·K6: 규칙 위반이 함께 있으면 HELD 우선
    @Test
    @DisplayName("S-CF-06b K7: 기간 없는 거래와 PRICE_OUT_OF_RANGE 거래가 함께 있으면 A는 HELD, 오류 행은 PRICE_OUT_OF_RANGE 1건뿐")
    void heldTakesPrecedenceOverCouponPeriodMissing() throws Exception {
        enterTrade("K7-A", PORTFOLIO_A, BOND_P, "BUY", D1, "T0", 1_000_000L, "10000.000");
        long priceBad = enterTrade("K7-B", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000L, "25000.000");
        closeIntake(D1);
        long runId = runId(runClose(D1, EXECUTION));

        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("HELD");
        assertThat(precheckErrors(runId))
                .extracting(e -> e.get("ruleName") + "|" + ((Number) e.get("tradeId")).longValue())
                .containsExactly("PRICE_OUT_OF_RANGE|" + priceBad);
        assertThat(positions(EXECUTION, PORTFOLIO_A)).isEmpty();
    }

    // K7: 할인채 제외
    @Test
    @DisplayName("S-CF-06c K7: 할인채는 결제일이 기간 밖이어도 제외 → A COMPLETED, A·ZP (1,000,000 / 990,000 / 2026-01-02), 결제 마감도 COMPLETED")
    void zeroCouponIsExcludedFromCouponPeriodCheck() throws Exception {
        enterTrade("K7-Z", PORTFOLIO_A, BOND_ZP, "BUY", D1, "T0", 1_000_000L, "9900.000");
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);

        assertThat((String) run.read("$.status")).isEqualTo("COMPLETED");
        assertThat(portfolioResult(runId(run), PORTFOLIO_A).get("status")).isEqualTo("COMPLETED");
        List<Row> exec = List.of(Row.of(PORTFOLIO_A, BOND_ZP, EXECUTION, 1_000_000L, 990_000L, "2026-01-02"));
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(exec);
        assertThat(assertReconciliationPassed(D1, EXECUTION)).isEqualTo(ExpectedStateHash.of(exec));

        runCloseExpectCompleted(D1, SETTLEMENT);
        assertThat(positions(SETTLEMENT)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_ZP, SETTLEMENT, 1_000_000L, 990_000L, "2026-01-02"));
        assertReconciliationPassed(D1, SETTLEMENT);
    }

    // ---------------- S-CF-07 AMOUNT_OVERFLOW 뒤 정정 ----------------

    // K6, O1, INV-11
    @Test
    @DisplayName("S-CF-07: AMOUNT_OVERFLOW로 FAILED된 A의 거래를 사유와 함께 취소하고 10,000,000 @10050으로 재입력 → PARTIAL [A] COMPLETED, A·X (10,000,000 / 10,050,000 / 2026-01-02), 대사 통과")
    void overflowCorrectedByCancelAndReentry() throws Exception {
        long overflow = enterTrade("OV-1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 900_000_000_000_000_000L,
                "20000.000");
        enterIsolationTradesForB();
        closeIntake(D1);
        long runId = runId(runClose(D1, EXECUTION));
        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("FAILED");
        assertThat((String) portfolioResult(runId, PORTFOLIO_A).get("holdReason")).contains("AMOUNT_OVERFLOW");

        cancelTrade(overflow, "수량 오입력 정정").andExpect(status().isOk());
        enterTrade(tradeRequestJson("OV-1R", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10050.000",
                "수량 정정 재입력"));
        DocumentContext partial = runPartialClose(D1, EXECUTION, PORTFOLIO_A);

        assertThat((String) partial.read("$.status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        List<Row> aRows = List.of(Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 10_000_000L, 10_050_000L, "2026-01-02"));
        assertThat(positions(EXECUTION, PORTFOLIO_A)).containsExactlyElementsOf(aRows);
        assertThat(portfolioResult(runId(partial), PORTFOLIO_A).get("stateHash")).isEqualTo(ExpectedStateHash.of(aRows));
        assertThat(activePostingCount(overflow, EXECUTION)).isZero();
        assertThat(assertReconciliationPassed(D1, EXECUTION))
                .isEqualTo(ExpectedStateHash.of(join(aRows, isolationBExecutionRows())));
        assertNoNegativePositions();
    }

    // ---------------- S-CF-08 만기 지급일 보류 ----------------

    // K1, K4, B6, O1, INV-11, INV-14
    @Test
    @DisplayName("S-CF-08: 만기 지급일 D2에 A가 다른 채권(C) 단가 오류로 HELD → A의 F 상환 없음, B 상환만. 정정(취소·재입력) 뒤 PARTIAL [A]가 A 상환을 채우고, 결제 마감 D2가 이표 200,000·80,000과 상환을 반영, 대사 통과")
    void heldOnMaturityDayFillsRedemptionAfterCorrection() throws Exception {
        enterTrade("MH-1", PORTFOLIO_A, BOND_F, "BUY", D1, "T0", 10_000_000L, "9990.000");
        enterTrade("MH-2", PORTFOLIO_B, BOND_F, "BUY", D1, "T0", 4_000_000L, "10000.000");
        closeBothBases(D1);

        long bad = enterTrade("MH-3", PORTFOLIO_A, BOND_C, "BUY", D2, "T0", 1_000_000L, "25000.000");
        closeIntake(D2);
        DocumentContext exec = runClose(D2, EXECUTION);
        long execRun = runId(exec);
        assertThat((String) exec.read("$.status")).isEqualTo("PARTIAL");
        assertThat(portfolioResult(execRun, PORTFOLIO_A).get("status")).isEqualTo("HELD");
        assertThat(precheckErrors(execRun))
                .extracting(e -> e.get("ruleName") + "|" + ((Number) e.get("tradeId")).longValue())
                .containsExactly("PRICE_OUT_OF_RANGE|" + bad);
        // 보류된 A는 상환도 반영하지 않는다
        assertThat(activeCashflows()).containsExactly(
                redemption(PORTFOLIO_B, BOND_F, 4, EXECUTION, "2026-01-05", 4_000_000L, 4_000_000L));
        assertThat(positions(EXECUTION, PORTFOLIO_A)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_F, EXECUTION, 10_000_000L, 9_990_000L, "2026-01-02"));
        assertThat(positions(EXECUTION, PORTFOLIO_B)).containsExactly(zero(PORTFOLIO_B, BOND_F, EXECUTION));
        assertReconciliationPassed(D2, EXECUTION);

        cancelTrade(bad, "단가 오입력 정정").andExpect(status().isOk());
        enterTrade(tradeRequestJson("MH-3R", PORTFOLIO_A, BOND_C, "BUY", D2, "T0", 1_000_000L, "10000.000",
                "단가 정정 재입력"));
        assertThat((String) runPartialClose(D2, EXECUTION, PORTFOLIO_A).read("$.status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D2)).isEqualTo("COMPLETED");
        List<Row> execRows = List.of(
                Row.of(PORTFOLIO_A, BOND_C, EXECUTION, 1_000_000L, 1_000_000L, "2026-01-05"),
                zero(PORTFOLIO_A, BOND_F, EXECUTION),
                zero(PORTFOLIO_B, BOND_F, EXECUTION));
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(execRows);
        assertThat(activeCashflows()).containsExactly(
                redemption(PORTFOLIO_A, BOND_F, 4, EXECUTION, "2026-01-05", 10_000_000L, 9_990_000L),
                redemption(PORTFOLIO_B, BOND_F, 4, EXECUTION, "2026-01-05", 4_000_000L, 4_000_000L));
        assertThat(assertReconciliationPassed(D2, EXECUTION)).isEqualTo(ExpectedStateHash.of(execRows));

        runCloseExpectCompleted(D2, SETTLEMENT);
        List<Row> settleRows = List.of(
                Row.of(PORTFOLIO_A, BOND_C, SETTLEMENT, 1_000_000L, 1_000_000L, "2026-01-05"),
                zero(PORTFOLIO_A, BOND_F, SETTLEMENT),
                zero(PORTFOLIO_B, BOND_F, SETTLEMENT));
        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(settleRows);
        assertThat(activeCashflows()).containsExactly(
                coupon(PORTFOLIO_A, BOND_F, 4, "2026-01-05", 10_000_000L, 200_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, EXECUTION, "2026-01-05", 10_000_000L, 9_990_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, SETTLEMENT, "2026-01-05", 10_000_000L, 9_990_000L),
                coupon(PORTFOLIO_B, BOND_F, 4, "2026-01-05", 4_000_000L, 80_000L),
                redemption(PORTFOLIO_B, BOND_F, 4, EXECUTION, "2026-01-05", 4_000_000L, 4_000_000L),
                redemption(PORTFOLIO_B, BOND_F, 4, SETTLEMENT, "2026-01-05", 4_000_000L, 4_000_000L));
        assertThat(holdingSummary(BOND_F, SETTLEMENT)).isZero();
        assertThat(holdingSummary(BOND_C, SETTLEMENT)).isEqualTo(1_000_000L);
        assertThat(assertReconciliationPassed(D2, SETTLEMENT)).isEqualTo(ExpectedStateHash.of(settleRows));
        assertNoNegativePositions();
    }
}
