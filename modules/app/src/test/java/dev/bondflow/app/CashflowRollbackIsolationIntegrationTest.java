package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;
import dev.bondflow.app.PortfolioFailureIsolationIntegrationTest.ControllableFaultInjector;

/**
 * 현금흐름 롤백·격리·금액 넘침·긴 사유(S-CF-02~05). 손계산: docs/conventions/golden-cases.md "S-CF".
 *
 * <p>근거: A2·K6(롤백은 그날 그 기준의 cashflow_posting도 ROLLED_BACK), INV-04·05, J6(포트폴리오 격리, 멱등 반영),
 * K6(AMOUNT_OVERFLOW는 그 포트폴리오만 FAILED, 새 규칙 이름 없음), K5(감사 사유 500자 = 문자 기준).
 * 장애 주입은 {@link ControllableFaultInjector#failingCashflows}("basis|portfolioId|bondId")로 한다.
 */
@DisplayName("현금흐름 롤백·격리 S-CF-02~05")
@Import(PortfolioFailureIsolationIntegrationTest.FaultConfig.class)
class CashflowRollbackIsolationIntegrationTest extends CashflowIntegrationTestBase {

    @Autowired
    ControllableFaultInjector faults;

    @BeforeEach
    @AfterEach
    void clearFaults() {
        faults.clear();
    }

    private int cashflowCount(String basis, String status) {
        return count("SELECT COUNT(*) FROM cashflow_posting WHERE basis = ? AND posting_status = ?", basis, status);
    }

    /** 같은 (포트폴리오, 채권, 회차, 종류, 기준)의 ACTIVE 현금흐름이 2행 이상인 키 수. */
    private int duplicateActiveCashflowKeys() {
        return count("""
                SELECT COUNT(*) FROM (
                    SELECT portfolio_id, bond_id, coupon_seq, event_type, basis FROM cashflow_posting
                     WHERE posting_status = 'ACTIVE'
                     GROUP BY portfolio_id, bond_id, coupon_seq, event_type, basis HAVING COUNT(*) > 1)
                """);
    }

    // ---------------- S-CF-02 롤백 → 재마감 ----------------

    // A2, K6, INV-04, INV-05
    @Test
    @DisplayName("S-CF-02: 결제 D2 롤백은 F 이표·상환을 ROLLED_BACK(rolled_back_by)하고 잔고·해시를 D1 스냅샷으로, 재마감은 같은 해시. 체결 D2도 같다")
    void rollbackAndRerunWithCashflows() throws Exception {
        enterTrade("RB-1", PORTFOLIO_A, BOND_F, "BUY", D1, "T0", 10_000_000L, "9990.000");
        enterTrade("RB-2", PORTFOLIO_B, BOND_Z, "BUY", D1, "T0", 5_000_000L, "9900.000");
        closeBothBases(D1);
        List<Row> settleD1 = List.of(
                Row.of(PORTFOLIO_A, BOND_F, SETTLEMENT, 10_000_000L, 9_990_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Z, SETTLEMENT, 5_000_000L, 4_950_000L, "2026-01-02"));
        List<Row> execD1 = List.of(
                Row.of(PORTFOLIO_A, BOND_F, EXECUTION, 10_000_000L, 9_990_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Z, EXECUTION, 5_000_000L, 4_950_000L, "2026-01-02"));
        assertThat(stateHash(SETTLEMENT, D1)).isEqualTo(ExpectedStateHash.of(settleD1));

        long execD2 = closeExecutionDay(D2);
        String execHash = stateHash(EXECUTION, D2);
        long settleD2 = runCloseExpectCompleted(D2, SETTLEMENT);
        String settleHash = stateHash(SETTLEMENT, D2);
        List<Row> settleD2Rows = List.of(zero(PORTFOLIO_A, BOND_F, SETTLEMENT),
                Row.of(PORTFOLIO_B, BOND_Z, SETTLEMENT, 5_000_000L, 4_950_000L, "2026-01-02"));
        assertThat(settleHash).isEqualTo(ExpectedStateHash.of(settleD2Rows));
        assertThat(cashflowCount(SETTLEMENT, "ACTIVE")).isEqualTo(2);

        // 결제 D2 롤백
        rollback(settleD2, "결제 정정").andExpect(status().isOk());
        assertThat(cashflowCount(SETTLEMENT, "ACTIVE")).isZero();
        assertThat(count("""
                SELECT COUNT(*) FROM cashflow_posting
                 WHERE basis = 'SETTLEMENT' AND posting_status = 'ROLLED_BACK' AND rolled_back_by = ?
                """, settleD2)).isEqualTo(2);
        assertThat(cashflowCount(EXECUTION, "ACTIVE")).isEqualTo(1);
        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(settleD1);
        assertThat(stateHash(SETTLEMENT, D2)).isEqualTo(ExpectedStateHash.of(settleD1));
        assertThat(holdingSummary(BOND_F, SETTLEMENT)).isEqualTo(10_000_000L);
        assertReconciliationPassed(D2, SETTLEMENT);

        long settleAgain = runCloseExpectCompleted(D2, SETTLEMENT);
        assertThat(stateHash(SETTLEMENT, D2)).isEqualTo(settleHash);
        assertThat(cashflowCount(SETTLEMENT, "ACTIVE")).isEqualTo(2);
        assertThat(cashflowCount(SETTLEMENT, "ROLLED_BACK")).isEqualTo(2);
        assertThat(activeCashflows()).contains(
                coupon(PORTFOLIO_A, BOND_F, 4, "2026-01-05", 10_000_000L, 200_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, SETTLEMENT, "2026-01-05", 10_000_000L, 9_990_000L));
        assertThat(duplicateActiveCashflowKeys()).isZero();

        // 결제 → 체결 역순으로 롤백(H2) 후 체결 재마감
        rollback(settleAgain, "체결까지 정정").andExpect(status().isOk());
        rollback(execD2, "체결 정정").andExpect(status().isOk());
        assertThat(cashflowCount(EXECUTION, "ACTIVE")).isZero();
        assertThat(count("""
                SELECT COUNT(*) FROM cashflow_posting
                 WHERE basis = 'EXECUTION' AND posting_status = 'ROLLED_BACK' AND rolled_back_by = ?
                """, execD2)).isEqualTo(1);
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(execD1);
        assertThat(stateHash(EXECUTION, D2)).isEqualTo(ExpectedStateHash.of(execD1));

        runCloseExpectCompleted(D2, EXECUTION);
        assertThat(stateHash(EXECUTION, D2)).isEqualTo(execHash);
        assertThat(cashflowCount(EXECUTION, "ACTIVE")).isEqualTo(1);
        assertThat(duplicateActiveCashflowKeys()).isZero();
        assertReconciliationPassed(D2, EXECUTION);
    }

    // ---------------- S-CF-03 현금흐름 격리 ----------------

    // J6 포트폴리오 격리, 멱등 반영, INV-06, INV-11
    @Test
    @DisplayName("S-CF-03: A의 F2 현금흐름 반영 중 예외 → A만 FAILED, B 상환은 반영. 장애 제거 후 PARTIAL [A]는 남은 현금흐름만 채워 키마다 ACTIVE 1행 (체결·결제 각각)")
    void cashflowFailureIsolatedAndPartialRecloseFills() throws Exception {
        enterTrade("IS-1", PORTFOLIO_A, BOND_F, "BUY", D1, "T0", 10_000_000L, "9990.000");
        enterTrade("IS-2", PORTFOLIO_A, BOND_F2, "BUY", D1, "T0", 10_000_000L, "10000.000");
        enterTrade("IS-3", PORTFOLIO_B, BOND_F, "BUY", D1, "T0", 4_000_000L, "10000.000");
        closeBothBases(D1);

        // 체결 D2
        faults.failingCashflows.add(EXECUTION + "|" + PORTFOLIO_A + "|" + BOND_F2);
        closeIntake(D2);
        DocumentContext exec = runClose(D2, EXECUTION);
        long execRun = ((Number) exec.read("$.closeRunId")).longValue();
        assertThat((String) exec.read("$.status")).isEqualTo("PARTIAL");
        assertThat(portfolioResult(execRun, PORTFOLIO_A).get("status")).isEqualTo("FAILED");
        assertThat(portfolioResult(execRun, PORTFOLIO_B).get("status")).isEqualTo("COMPLETED");
        assertThat(positions(EXECUTION, PORTFOLIO_B)).containsExactly(zero(PORTFOLIO_B, BOND_F, EXECUTION));
        assertThat(activeCashflows()).contains(
                redemption(PORTFOLIO_B, BOND_F, 4, EXECUTION, "2026-01-05", 4_000_000L, 4_000_000L));
        assertReconciliationPassed(D2, EXECUTION);

        faults.clear();
        assertThat((String) runPartialClose(D2, EXECUTION, PORTFOLIO_A).read("$.status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D2)).isEqualTo("COMPLETED");
        assertThat(cashflowCount(EXECUTION, "ACTIVE")).isEqualTo(3);
        assertThat(duplicateActiveCashflowKeys()).isZero();
        assertThat(positions(EXECUTION)).containsExactly(
                zero(PORTFOLIO_A, BOND_F, EXECUTION), zero(PORTFOLIO_A, BOND_F2, EXECUTION),
                zero(PORTFOLIO_B, BOND_F, EXECUTION));
        assertReconciliationPassed(D2, EXECUTION);

        // 결제 D2: A의 F에서 실패
        faults.failingCashflows.add(SETTLEMENT + "|" + PORTFOLIO_A + "|" + BOND_F);
        DocumentContext settle = runClose(D2, SETTLEMENT);
        long settleRun = ((Number) settle.read("$.closeRunId")).longValue();
        assertThat((String) settle.read("$.status")).isEqualTo("PARTIAL");
        assertThat(portfolioResult(settleRun, PORTFOLIO_A).get("status")).isEqualTo("FAILED");
        assertThat(activeCashflows()).contains(
                coupon(PORTFOLIO_B, BOND_F, 4, "2026-01-05", 4_000_000L, 80_000L),
                redemption(PORTFOLIO_B, BOND_F, 4, SETTLEMENT, "2026-01-05", 4_000_000L, 4_000_000L));
        assertReconciliationPassed(D2, SETTLEMENT);

        faults.clear();
        assertThat((String) runPartialClose(D2, SETTLEMENT, PORTFOLIO_A).read("$.status")).isEqualTo("COMPLETED");
        assertThat(settlementCloseStatus(D2)).isEqualTo("COMPLETED");
        assertThat(cashflowCount(SETTLEMENT, "ACTIVE")).isEqualTo(6);
        assertThat(duplicateActiveCashflowKeys()).isZero();
        assertThat(activeCashflows()).contains(
                coupon(PORTFOLIO_A, BOND_F, 4, "2026-01-05", 10_000_000L, 200_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, SETTLEMENT, "2026-01-05", 10_000_000L, 9_990_000L),
                coupon(PORTFOLIO_A, BOND_F2, 2, "2026-01-05", 10_000_000L, 250_000L),
                redemption(PORTFOLIO_A, BOND_F2, 2, SETTLEMENT, "2026-01-05", 10_000_000L, 10_000_000L));
        assertThat(positions(SETTLEMENT)).containsExactly(
                zero(PORTFOLIO_A, BOND_F, SETTLEMENT), zero(PORTFOLIO_A, BOND_F2, SETTLEMENT),
                zero(PORTFOLIO_B, BOND_F, SETTLEMENT));
        assertThat(holdingSummary(BOND_F, SETTLEMENT)).isZero();
        assertReconciliationPassed(D2, SETTLEMENT);
        assertNoNegativePositions();
    }

    // ---------------- S-CF-04 금액 넘침 ----------------

    // K6 AMOUNT_OVERFLOW
    @Test
    @DisplayName("S-CF-04: 단가환산금액이 NUMBER(18,0)을 넘는 거래(9×10^17 × 20000 / 10000 = 1.8×10^18)가 있으면 A만 FAILED(hold_reason에 AMOUNT_OVERFLOW), 사전점검 오류 행 없음, B는 정상")
    void amountOverflowFailsOnlyThatPortfolio() throws Exception {
        enterTrade("OV-1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 900_000_000_000_000_000L, "20000.000");
        enterIsolationTradesForB();
        closeIntake(D1);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(1);
        Map<String, Object> a = portfolioResult(runId, PORTFOLIO_A);
        assertThat(a.get("status")).isEqualTo("FAILED");
        assertThat((String) a.get("holdReason")).contains("AMOUNT_OVERFLOW");
        assertThat(precheckErrors(runId)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM precheck_error")).isZero();
        assertThat(positions(EXECUTION, PORTFOLIO_A)).isEmpty();
        assertThat(portfolioResult(runId, PORTFOLIO_B).get("stateHash")).isEqualTo(H_B_EXEC);
        assertThat(positions(EXECUTION, PORTFOLIO_B)).containsExactlyElementsOf(isolationBExecutionRows());
        assertReconciliationPassed(D1, EXECUTION);
    }

    // K6: 다른 규칙 오류가 있으면 HELD가 우선
    @Test
    @DisplayName("S-CF-04b: 넘침 거래와 PRICE_OUT_OF_RANGE 거래가 함께 있으면 A는 HELD, 오류 행은 PRICE_OUT_OF_RANGE 1건뿐")
    void heldTakesPrecedenceOverOverflow() throws Exception {
        enterTrade("OV-1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 900_000_000_000_000_000L, "20000.000");
        long bad = enterTrade("OV-2", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000L, "25000.000");
        closeIntake(D1);
        long runId = ((Number) runClose(D1, EXECUTION).read("$.closeRunId")).longValue();

        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("HELD");
        assertThat(precheckErrors(runId)).extracting(e -> e.get("ruleName") + "|" + ((Number) e.get("tradeId")).longValue())
                .containsExactly("PRICE_OUT_OF_RANGE|" + bad);
    }

    // ---------------- S-CF-05 한글 500자 사유 ----------------

    // K5 (V4: change_audit.reason VARCHAR2(500 CHAR))
    @Test
    @DisplayName("S-CF-05: 한글 500자 사유로 롤백하면 200이고 감사 사유에 그대로 저장된다. 501자는 400 VALIDATION_FAILED")
    void koreanReasonOf500Chars() throws Exception {
        enterTrade("KR-1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10000.000");
        long run = closeExecutionDay(D1);
        String reason = "가".repeat(500);

        assertProblem(rollback(run, reason + "나"), 400, "VALIDATION_FAILED");
        rollback(run, reason).andExpect(status().isOk());

        String stored = jdbc.queryForObject("SELECT reason FROM change_audit WHERE action = 'ROLLBACK'", String.class);
        assertThat(stored).isEqualTo(reason).hasSize(500);
        assertThat(executionCloseStatus(D1)).isEqualTo("NOT_STARTED");
    }
}
