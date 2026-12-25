package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.CloseRestartIntegrationTest.FailingSnapshotService;
import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 이표·상환이 있는 날의 결제 마감 재시작(S-CF-09). 손계산: docs/conventions/golden-cases.md "S-CF-09".
 *
 * <p>근거: B9(재시작은 실패한 Step부터), H7(수동 재시작), INV-04(재실행 중복 반영 0), J6 멱등 반영.
 * Job 수준 실패는 {@link CloseRestartIntegrationTest}와 같이 SNAPSHOT 단계에서 한 번 예외를 내서 만든다.
 * POST_CASHFLOWS는 SNAPSHOT 앞에서 이미 커밋됐으므로 재시작이 현금흐름을 다시 넣으면 안 된다.
 */
@DisplayName("현금흐름 재시작 S-CF-09")
@Import(CloseRestartIntegrationTest.SnapshotFaultConfig.class)
class CashflowRestartIntegrationTest extends CashflowIntegrationTestBase {

    @Autowired
    FailingSnapshotService snapshotFault;

    @BeforeEach
    @AfterEach
    void clearFault() {
        snapshotFault.failuresLeft.set(0);
    }

    // B9, H7, INV-04, INV-14
    @Test
    @DisplayName("S-CF-09: F 지급일 D2 결제 마감이 스냅샷 단계에서 실패 → restart(같은 closeRunId) → COMPLETED. 이표 200,000·80,000과 상환이 키마다 ACTIVE 1행, 해시 = 손계산 해시, 대사 통과")
    void restartSettlementCloseWithCashflows() throws Exception {
        enterTrade("RS-1", PORTFOLIO_A, BOND_F, "BUY", D1, "T0", 10_000_000L, "9990.000");
        enterTrade("RS-2", PORTFOLIO_B, BOND_F, "BUY", D1, "T0", 4_000_000L, "10000.000");
        closeBothBases(D1);
        closeExecutionDay(D2);

        snapshotFault.failuresLeft.set(1);
        DocumentContext failed = runClose(D2, SETTLEMENT);
        assertThat((String) failed.read("$.status")).as("Job 수준 실패: %s", failed.jsonString()).isEqualTo("FAILED");
        long runId = ((Number) failed.read("$.closeRunId")).longValue();
        assertThat(settlementCloseStatus(D2)).isEqualTo("FAILED");
        assertThat(snapshots(D2, SETTLEMENT)).isEmpty();
        assertThat(snapshotFault.failuresLeft.get()).isZero();

        mvc.perform(MockMvcRequestBuilders.post("/api/close-runs/{id}/restart", runId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"재시작\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.closeRunId").value(runId));
        DocumentContext done = awaitCloseRun(runId);

        List<Row> settleRows = List.of(zero(PORTFOLIO_A, BOND_F, SETTLEMENT), zero(PORTFOLIO_B, BOND_F, SETTLEMENT));
        assertThat((String) done.read("$.status")).isEqualTo("COMPLETED");
        assertThat((String) done.read("$.stateHash")).isEqualTo(ExpectedStateHash.of(settleRows));
        assertThat(settlementCloseStatus(D2)).isEqualTo("COMPLETED");
        assertThat(count("""
                SELECT COUNT(*) FROM close_execution
                 WHERE biz_date = TO_DATE(?, 'YYYY-MM-DD') AND basis = 'SETTLEMENT'
                """, D2)).isEqualTo(1);

        assertThat(activeCashflows()).containsExactly(
                coupon(PORTFOLIO_A, BOND_F, 4, "2026-01-05", 10_000_000L, 200_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, EXECUTION, "2026-01-05", 10_000_000L, 9_990_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, SETTLEMENT, "2026-01-05", 10_000_000L, 9_990_000L),
                coupon(PORTFOLIO_B, BOND_F, 4, "2026-01-05", 4_000_000L, 80_000L),
                redemption(PORTFOLIO_B, BOND_F, 4, EXECUTION, "2026-01-05", 4_000_000L, 4_000_000L),
                redemption(PORTFOLIO_B, BOND_F, 4, SETTLEMENT, "2026-01-05", 4_000_000L, 4_000_000L));
        assertThat(count("SELECT COUNT(*) FROM cashflow_posting WHERE basis = 'SETTLEMENT'")).isEqualTo(4);
        assertThat(count("""
                SELECT COUNT(*) FROM cashflow_posting WHERE basis = 'SETTLEMENT' AND close_execution_id <> ?
                """, runId)).isZero();
        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(settleRows);
        assertThat(snapshots(D2, SETTLEMENT)).containsExactlyElementsOf(settleRows);
        assertThat(snapshotAccrued(D2, SETTLEMENT)).containsExactly(
                accrued(PORTFOLIO_A, BOND_F, 0L, 0L), accrued(PORTFOLIO_B, BOND_F, 0L, 0L));
        assertThat(holdingSummary(BOND_F, SETTLEMENT)).isZero();
        assertThat(assertReconciliationPassed(D2, SETTLEMENT)).isEqualTo(ExpectedStateHash.of(settleRows));
        assertNoNegativePositions();
    }
}
