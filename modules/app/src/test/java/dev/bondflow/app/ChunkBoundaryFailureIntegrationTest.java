package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;
import dev.bondflow.app.PortfolioFailureIsolationIntegrationTest.ControllableFaultInjector;

/**
 * 청크 경계에 걸친 실패와 부분 재마감(2주차 리뷰 차단 5). 손계산: golden-cases.md "S-CHUNK".
 *
 * <p>청크 크기 1(CHUNK 모드)이라 S1 반영은 커밋되고 S2 반영에서 장애가 난다. J6 "멱등 반영: 부분 재마감은 남은 거래만 반영",
 * J7 반영 순서 점검은 이미 반영된 S1을 다시 모의하지 않아야 한다(현재 잔고 400,000에서 S2만). 그렇지 않으면 S2가
 * SELL_EXCEEDS_AVAILABLE로 잘못 보류된다.
 */
@DisplayName("청크 경계 실패와 부분 재마감 S-CHUNK")
@TestPropertySource(properties = {"bondflow.close.posting-mode=CHUNK", "bondflow.close.chunk-size=1"})
@Import(PortfolioFailureIsolationIntegrationTest.FaultConfig.class)
class ChunkBoundaryFailureIntegrationTest extends CloseIntegrationTestBase {

    @Autowired
    ControllableFaultInjector faults;

    @BeforeEach
    @AfterEach
    void clearFaults() {
        faults.clear();
    }

    // 리뷰 차단 5, INV-04, INV-06, INV-11, J6, J7
    @Test
    @DisplayName("S2 반영에서 실패 → A FAILED·S1 반영은 남음 → 장애 제거 후 PARTIAL [A]는 보류 없이 COMPLETED, S1·S2 각 1회, A·X 잔고 300,000, B는 처음부터 반영, 대사 통과")
    void partialRecloseAfterChunkBoundaryFailure() throws Exception {
        // D1: A가 100단위(1,000,000) 매수
        enterTrade("CK-0", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 1_000_000L, "10000.000");
        closeExecutionDay(D1);

        // D2: A 매도 S1 60단위, S2 10단위 / B 정상 매수
        enterTrade("CK-S2", PORTFOLIO_A, BOND_X, "SELL", D2, "T0", 100_000L, "10100.000");
        enterTrade("CK-S1", PORTFOLIO_A, BOND_X, "SELL", D2, "T0", 600_000L, "10100.000");
        enterTrade("CK-B", PORTFOLIO_B, BOND_Y, "BUY", D2, "T0", 500_000L, "10000.000");
        closeIntake(D2);
        long s1 = tradeIdOf("CK-S1");
        long s2 = tradeIdOf("CK-S2");
        faults.failingTrades.add(s2);

        DocumentContext first = runClose(D2, EXECUTION);
        long firstRun = ((Number) first.read("$.closeRunId")).longValue();
        assertThat((String) first.read("$.status")).isEqualTo("PARTIAL");
        assertThat(portfolioResult(firstRun, PORTFOLIO_A).get("status")).isEqualTo("FAILED");
        assertThat(portfolioResult(firstRun, PORTFOLIO_B).get("status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D2)).isEqualTo("PARTIAL");
        // 청크 크기 1: S1은 커밋됨, S2는 없음
        assertThat(activePostingCount(s1, EXECUTION)).isEqualTo(1);
        assertThat(activePostingCount(s2, EXECUTION)).isZero();
        assertThat(positions(EXECUTION)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 400_000L, 400_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 500_000L, 500_000L, "2026-01-05"));
        assertReconciliationPassed(D2, EXECUTION);

        faults.clear();
        DocumentContext partial = runPartialClose(D2, EXECUTION, PORTFOLIO_A);
        long partialRun = ((Number) partial.read("$.closeRunId")).longValue();
        assertThat((String) partial.read("$.status")).isEqualTo("COMPLETED");
        assertThat(((Number) partial.read("$.heldPortfolioCount")).intValue()).isZero();
        assertThat(((Number) partial.read("$.processedCount")).longValue()).isEqualTo(1L);
        assertThat(precheckErrors(partialRun)).isEmpty();
        assertThat(portfolioResult(partialRun, PORTFOLIO_A).get("status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D2)).isEqualTo("COMPLETED");

        assertThat(activePostingCount(s1, EXECUTION)).isEqualTo(1);
        assertThat(activePostingCount(s2, EXECUTION)).isEqualTo(1);
        assertThat(duplicateActivePostingKeys()).isZero();
        assertThat(asLong(activePosting("CK-S1", EXECUTION), "CLOSE_EXECUTION_ID")).isEqualTo(firstRun);
        assertThat(asLong(activePosting("CK-S1", EXECUTION), "AMOUNT_DELTA")).isEqualTo(-600_000L);
        assertThat(asLong(activePosting("CK-S1", EXECUTION), "REALIZED_PNL")).isEqualTo(6_000L);
        assertThat(asLong(activePosting("CK-S2", EXECUTION), "CLOSE_EXECUTION_ID")).isEqualTo(partialRun);
        assertThat(asLong(activePosting("CK-S2", EXECUTION), "AMOUNT_DELTA")).isEqualTo(-100_000L);
        assertThat(asLong(activePosting("CK-S2", EXECUTION), "REALIZED_PNL")).isEqualTo(1_000L);
        assertThat(asLong(activePosting("CK-B", EXECUTION), "CLOSE_EXECUTION_ID")).isEqualTo(firstRun);

        java.util.List<Row> expected = java.util.List.of(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 300_000L, 300_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 500_000L, 500_000L, "2026-01-05"));
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(expected);
        assertThat(snapshots(D2, EXECUTION)).containsExactlyElementsOf(expected);
        assertThat(holdingSummary(BOND_X, EXECUTION)).isEqualTo(300_000L);
        assertThat(assertReconciliationPassed(D2, EXECUTION)).isEqualTo(ExpectedStateHash.of(expected));
        assertNoNegativePositions();
    }
}
