package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * INV-08: NAIVE 모드와 CHUNK 모드의 마감 후 상태 해시가 같다(A4 "2주차 정합성 테스트는 두 모드 모두에서 같은 상태 해시").
 *
 * <p>두 모드는 설정 {@code bondflow.close.posting-mode}가 달라 Spring 컨텍스트가 따로 뜬다. 그래서 두 컨텍스트의 해시를
 * 서로 비교하지 않고, 각 모드가 낸 해시를 손계산 잔고로 테스트가 직접 계산한 기대 해시(B11, sha256sum으로 따로 확인한 값)와
 * 비교한다. 두 하위 클래스가 같은 기대값을 통과하면 두 모드의 해시가 같다.
 */
abstract class PostingModeScenarioTestBase extends CloseIntegrationTestBase {

    // INV-08, S-FLOW-01
    @Test
    @DisplayName("INV-08: S-FLOW-01 체결 D1·결제 D1·체결 D2·결제 D2 마감 실행 해시가 손계산 해시와 같다")
    void flowHashesMatchHandCalculation() throws Exception {
        enterFlowTrades();
        long execD1 = closeExecutionDay(D1);
        assertThat((String) getJson("/api/close-runs/{id}", execD1).read("$.stateHash")).isEqualTo(H_EXEC_0102);
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(flowExecutionRows());

        long settleD1 = runCloseExpectCompleted(D1, SETTLEMENT);
        assertThat((String) getJson("/api/close-runs/{id}", settleD1).read("$.stateHash")).isEqualTo(H_SETL_0102);

        long execD2 = closeExecutionDay(D2);
        assertThat((String) getJson("/api/close-runs/{id}", execD2).read("$.stateHash")).isEqualTo(H_EXEC_0102);
        long settleD2 = runCloseExpectCompleted(D2, SETTLEMENT);
        assertThat((String) getJson("/api/close-runs/{id}", settleD2).read("$.stateHash")).isEqualTo(H_SETL_0105);
        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(flowSettlementRowsD2());

        assertReconciliationPassed(D2, EXECUTION);
        assertReconciliationPassed(D2, SETTLEMENT);
    }

    // INV-08 + INV-06 + INV-11: 보류 포트폴리오가 있을 때도 모드와 무관
    @Test
    @DisplayName("INV-08: 보류(PRICE_OUT_OF_RANGE) → O1 정정 → PARTIAL 재마감에서도 B 포트폴리오 해시와 최종 해시가 손계산과 같다")
    void heldAndPartialRecloseHashesMatch() throws Exception {
        long bad = enterTrade("M-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "25000.000");
        enterIsolationTradesForB();
        closeIntake(D1);
        DocumentContext first = runClose(D1, EXECUTION);
        long firstRun = ((Number) first.read("$.closeRunId")).longValue();
        assertThat((String) first.read("$.status")).isEqualTo("PARTIAL");
        assertThat(portfolioResult(firstRun, PORTFOLIO_B).get("stateHash")).isEqualTo(H_B_EXEC);

        cancelTrade(bad, "단가 오입력").andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        enterTrade(tradeRequestJson("M-A1R", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10050.000",
                "단가 정정 재입력"));
        DocumentContext partial = runPartialClose(D1, EXECUTION, PORTFOLIO_A);
        assertThat((String) partial.read("$.status")).isEqualTo("COMPLETED");

        Row a = Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 10_000_000L, 10_050_000L, "2026-01-02");
        assertThat(portfolioResult(((Number) partial.read("$.closeRunId")).longValue(), PORTFOLIO_A).get("stateHash"))
                .isEqualTo(ExpectedStateHash.of(a));
        assertThat((String) partial.read("$.stateHash")).isEqualTo(ExpectedStateHash.of(
                a,
                Row.of(PORTFOLIO_B, BOND_X, EXECUTION, 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02")));
        assertThat(duplicateActivePostingKeys()).isZero();
    }

    // INV-08 + INV-04: 롤백 후 재마감도 같은 해시
    @Test
    @DisplayName("INV-08: 체결 D1 롤백 → 재마감 해시가 첫 마감 해시(H-EXEC-0102)와 같고 중복 반영 0")
    void rollbackAndRerunHashMatches() throws Exception {
        enterFlowTrades();
        long run = closeExecutionDay(D1);
        rollback(run, "모드 비교").andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(ExpectedStateHash.EMPTY);

        long rerun = runCloseExpectCompleted(D1, EXECUTION);
        assertThat((String) getJson("/api/close-runs/{id}", rerun).read("$.stateHash")).isEqualTo(H_EXEC_0102);
        assertThat(duplicateActivePostingKeys()).isZero();
    }
}
