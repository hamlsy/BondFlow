package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;

/**
 * 마감 정상 흐름(S-FLOW-01). 손계산: docs/conventions/golden-cases.md "S-FLOW-01".
 * 거래 입력 → 입력 마감 → 체결 마감 FULL → 결제 마감(T0는 같은 날, T1은 다음 영업일).
 *
 * <p>근거: H1(기준별 마감), H2(결제 D는 체결 D 뒤), J4(가중평균 취득일), J5(스냅샷 경과이자), J6(반영 행·스냅샷·해시),
 * B2(이동평균), B11(상태 해시). 대사 API는 INV-01·02·03.
 */
@DisplayName("마감 정상 흐름 S-FLOW-01")
class CloseRunFlowIntegrationTest extends CloseIntegrationTestBase {

    // 필수 테스트 1·3, INV-01·02·03, J4·J5·J6
    @Test
    @DisplayName("체결 마감 D1: 202 비동기 시작 → COMPLETED, 반영 5행·잔고·합계·스냅샷(경과이자)·해시가 손계산과 같고 대사 통과")
    void executionCloseMatchesHandCalculation() throws Exception {
        enterFlowTrades();
        closeIntake(D1);

        MvcResult started = postCloseRun(closeRunJson(D1, EXECUTION, "FULL"))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", Matchers.containsString("/api/close-runs/")))
                .andExpect(jsonPath("$.bizDate").value(D1))
                .andExpect(jsonPath("$.basis").value(EXECUTION))
                .andExpect(jsonPath("$.scope").value("FULL"))
                .andExpect(jsonPath("$.requestedBy").value(ACTOR))
                .andExpect(jsonPath("$.status").value(Matchers.in(List.of("REQUESTED", "RUNNING", "COMPLETED"))))
                .andReturn();
        long runId = ((Number) JsonPath.read(started.getResponse().getContentAsString(), "$.closeRunId")).longValue();
        assertThat(started.getResponse().getHeader("Location")).endsWith("/api/close-runs/" + runId);

        DocumentContext run = awaitCloseRun(runId);
        assertThat((String) run.read("$.status")).isEqualTo("COMPLETED");
        assertThat(((Number) run.read("$.processedCount")).longValue()).isEqualTo(5L);
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isZero();
        assertThat((String) run.read("$.stateHash")).isEqualTo(H_EXEC_0102);
        assertThat((String) run.read("$.startedAt")).isNotNull();
        assertThat((String) run.read("$.endedAt")).isNotNull();
        assertThat((String) run.read("$.logicVersion")).isNotBlank();
        assertThat((Object) run.read("$.failureReason")).isNull();

        // 업무일 상태: 체결 COMPLETED, 결제 NOT_STARTED, 입력 CLOSED 유지
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(settlementCloseStatus(D1)).isEqualTo("NOT_STARTED");
        assertThat(businessDayRow(D1).get("INTAKE_STATUS")).isEqualTo("CLOSED");

        // 반영 행 (J6: 매수 +수량/+단가환산금액, 매도 −수량/−장부 감소분, realized_pnl은 매도만)
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE basis = 'EXECUTION'")).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE basis = 'SETTLEMENT'")).isZero();
        assertPosting("N-A1", EXECUTION, runId, 30_000_000L, 30_150_000L, null);
        assertPosting("N-A2", EXECUTION, runId, 20_000_000L, 19_753_086L, null);
        assertPosting("N-A3", EXECUTION, runId, -7_000_000L, -6_986_432L, 83_568L);
        assertPosting("N-B1", EXECUTION, runId, 5_000_000L, 5_000_000L, null);
        assertPosting("N-B2", EXECUTION, runId, 10_000_000L, 10_150_000L, null);

        // 잔고·해시 (B2 이동평균, J4 같은 날 추가 매수는 날짜 유지, B11)
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
        assertThat(positions(SETTLEMENT)).isEmpty();
        assertThat(ExpectedStateHash.of(positions(EXECUTION))).isEqualTo(H_EXEC_0102);

        // 채권별 합계 (ADR-003)
        assertThat(holdingSummary(BOND_X, EXECUTION)).isEqualTo(53_000_000L);
        assertThat(holdingSummary(BOND_Y, EXECUTION)).isEqualTo(5_000_000L);

        // 스냅샷 (J6: 그 기준 POSITION 전부, J5: 경과이자)
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
        assertThat(snapshotApi(D1, EXECUTION)).containsExactly(
                snapshotLine(PORTFOLIO_A, BOND_X, EXECUTION, 43_000_000L, 42_916_654L, "2026-01-02", 453_162L, runId),
                snapshotLine(PORTFOLIO_B, BOND_X, EXECUTION, 10_000_000L, 10_150_000L, "2026-01-02", 105_386L, runId),
                snapshotLine(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02", 9_478L, runId));

        // 잔고 API
        List<Map<String, Object>> apiPositions = getJson("/api/positions?basis={b}", EXECUTION).read("$");
        assertThat(apiPositions).extracting(CloseRunFlowIntegrationTest::positionLine).containsExactly(
                "9200001|9300001|EXECUTION|43000000|42916654|2026-01-02",
                "9200002|9300001|EXECUTION|10000000|10150000|2026-01-02",
                "9200002|9300002|EXECUTION|5000000|5000000|2026-01-02");

        // 거래의 경과이자·결제금액 (J6 사전점검이 채움, B3 ACT_ACT_ICMA, B1 결제금액 = 단가환산금액 + 경과이자)
        assertTradeAmounts("N-A1", 316_160L, 30_466_160L);
        assertTradeAmounts("N-A2", 216_574L, 19_969_660L);
        assertTradeAmounts("N-A3", 73_770L, 7_143_770L);
        assertTradeAmounts("N-B1", 10_714L, 5_010_714L);
        assertTradeAmounts("N-B2", 105_386L, 10_255_386L);

        // 포트폴리오별 결과와 포트폴리오 해시
        Map<String, Object> a = portfolioResult(runId, PORTFOLIO_A);
        assertThat(a.get("status")).isEqualTo("COMPLETED");
        assertThat(((Number) a.get("processedCount")).longValue()).isEqualTo(3L);
        assertThat(((Number) a.get("precheckErrorCount")).intValue()).isZero();
        assertThat(a.get("stateHash")).isEqualTo(ExpectedStateHash.of(flowExecutionRows().subList(0, 1)));
        Map<String, Object> b = portfolioResult(runId, PORTFOLIO_B);
        assertThat(b.get("status")).isEqualTo("COMPLETED");
        assertThat(((Number) b.get("processedCount")).longValue()).isEqualTo(2L);
        assertThat(b.get("stateHash")).isEqualTo(H_B_EXEC);
        assertThat(precheckErrors(runId)).isEmpty();

        // 마감 단계 (H1 체결 기준: PRECHECK → POST_TRADES → POST_REDEMPTION → SNAPSHOT)
        assertSteps(runId, "PRECHECK", "POST_TRADES", "POST_REDEMPTION", "SNAPSHOT");

        // 대사 (INV-01·02·03), 해시는 대사 API와 마감 실행이 같다
        assertThat(assertReconciliationPassed(D1, EXECUTION)).isEqualTo(H_EXEC_0102);
        assertThat(inv03Check(D1, EXECUTION).get("skipped")).isNotEqualTo(Boolean.TRUE);
        assertNoNegativePositions();
    }

    // H2(T0 결제는 같은 날 결제 마감), INV-01·02·03
    @Test
    @DisplayName("결제 마감 D1: T0 거래 3건만 결제 기준 반영, 매도 장부 감소분은 결제 순서의 이동평균(7,035,000원), 체결 기준은 그대로")
    void settlementCloseSameDayForT0() throws Exception {
        enterFlowTrades();
        closeExecutionDay(D1);

        long runId = runCloseExpectCompleted(D1, SETTLEMENT);
        DocumentContext run = getJson("/api/close-runs/{id}", runId);
        assertThat(((Number) run.read("$.processedCount")).longValue()).isEqualTo(3L);
        assertThat((String) run.read("$.stateHash")).isEqualTo(H_SETL_0102);
        assertThat(settlementCloseStatus(D1)).isEqualTo("COMPLETED");

        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE basis = 'SETTLEMENT'")).isEqualTo(3);
        assertPosting("N-A1", SETTLEMENT, runId, 30_000_000L, 30_150_000L, null);
        // K3: 결제일 01-02 − max(X seq2 시작 2025-09-15, 직전 결제 취득일 01-02) = 0일 → 0 (golden-cases S-FLOW-01)
        assertPosting("N-A3", SETTLEMENT, runId, -7_000_000L, -7_035_000L, 35_000L, 0L);
        assertPosting("N-B2", SETTLEMENT, runId, 10_000_000L, 10_150_000L, null);
        assertThat(activePostingCount(tradeIdOf("N-A2"), SETTLEMENT)).isZero();
        assertThat(activePostingCount(tradeIdOf("N-B1"), SETTLEMENT)).isZero();

        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(flowSettlementRowsD1());
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
        assertThat(holdingSummary(BOND_X, SETTLEMENT)).isEqualTo(33_000_000L);
        assertThat(holdingSummary(BOND_Y, SETTLEMENT)).isZero();

        assertThat(snapshotApi(D1, SETTLEMENT)).containsExactly(
                snapshotLine(PORTFOLIO_A, BOND_X, SETTLEMENT, 23_000_000L, 23_115_000L, "2026-01-02", 242_389L, runId),
                snapshotLine(PORTFOLIO_B, BOND_X, SETTLEMENT, 10_000_000L, 10_150_000L, "2026-01-02", 105_386L, runId));

        // H1 결제 기준: PRECHECK → POST_TRADES → POST_CASHFLOWS → SNAPSHOT (X·Y 지급일이 D1이 아니라 현금흐름 0행)
        assertSteps(runId, "PRECHECK", "POST_TRADES", "POST_CASHFLOWS", "SNAPSHOT");
        assertThat(count("SELECT COUNT(*) FROM cashflow_posting")).isZero();

        assertThat(assertReconciliationPassed(D1, SETTLEMENT)).isEqualTo(H_SETL_0102);
        assertThat(assertReconciliationPassed(D1, EXECUTION)).isEqualTo(H_EXEC_0102);
        assertNoNegativePositions();
    }

    // H2(T1 결제는 다음 영업일), J4(결제 기준 취득일 절사), J5(D2 경과이자), INV-03
    @Test
    @DisplayName("D2: 거래 없는 체결 마감도 잔고 전체를 스냅샷으로 남기고, 결제 마감 D2가 T1 거래 2건을 반영해 A·X 취득일이 2026-01-03이 된다")
    void nextBusinessDaySettlesT1() throws Exception {
        enterFlowTrades();
        closeExecutionDay(D1);
        runCloseExpectCompleted(D1, SETTLEMENT);

        long execD2 = closeExecutionDay(D2);
        assertThat(((Number) getJson("/api/close-runs/{id}", execD2).read("$.processedCount")).longValue()).isZero();
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
        assertThat(snapshotApi(D2, EXECUTION)).containsExactly(
                snapshotLine(PORTFOLIO_A, BOND_X, EXECUTION, 43_000_000L, 42_916_654L, "2026-01-02", 465_635L, execD2),
                snapshotLine(PORTFOLIO_B, BOND_X, EXECUTION, 10_000_000L, 10_150_000L, "2026-01-02", 108_287L, execD2),
                snapshotLine(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02", 10_714L, execD2));

        long settleD2 = runCloseExpectCompleted(D2, SETTLEMENT);
        DocumentContext run = getJson("/api/close-runs/{id}", settleD2);
        assertThat(((Number) run.read("$.processedCount")).longValue()).isEqualTo(2L);
        assertThat((String) run.read("$.stateHash")).isEqualTo(H_SETL_0105);

        assertPosting("N-A2", SETTLEMENT, settleD2, 20_000_000L, 19_753_086L, null);
        assertPosting("N-B1", SETTLEMENT, settleD2, 5_000_000L, 5_000_000L, null);
        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(flowSettlementRowsD2());
        assertThat(holdingSummary(BOND_X, SETTLEMENT)).isEqualTo(53_000_000L);
        assertThat(holdingSummary(BOND_Y, SETTLEMENT)).isEqualTo(5_000_000L);
        assertThat(snapshotApi(D2, SETTLEMENT)).containsExactly(
                snapshotLine(PORTFOLIO_A, BOND_X, SETTLEMENT, 43_000_000L, 42_868_086L, "2026-01-03", 465_635L, settleD2),
                snapshotLine(PORTFOLIO_B, BOND_X, SETTLEMENT, 10_000_000L, 10_150_000L, "2026-01-02", 108_287L, settleD2),
                snapshotLine(PORTFOLIO_B, BOND_Y, SETTLEMENT, 5_000_000L, 5_000_000L, "2026-01-05", 10_714L, settleD2));
        // D1 스냅샷은 그대로 남는다
        assertThat(snapshots(D1, SETTLEMENT)).containsExactlyElementsOf(flowSettlementRowsD1());

        assertThat(assertReconciliationPassed(D2, SETTLEMENT)).isEqualTo(H_SETL_0105);
        assertThat(assertReconciliationPassed(D2, EXECUTION)).isEqualTo(H_EXEC_0102);
        // INV-03은 그 기준의 마지막 COMPLETED 업무일에서만 검사한다(openapi /api/reconciliation)
        assertThat(inv03Check(D1, SETTLEMENT).get("skipped")).isEqualTo(Boolean.TRUE);
        assertThat(inv03Check(D2, SETTLEMENT).get("skipped")).isNotEqualTo(Boolean.TRUE);
        assertNoNegativePositions();
    }

    // ---------------- 도우미 ----------------

    /** 매수와 체결 기준 매도: holding_interest NULL(K3). */
    private void assertPosting(String tradeRef, String basis, long closeRunId, long quantityDelta, long amountDelta,
                               Long realizedPnl) {
        assertPosting(tradeRef, basis, closeRunId, quantityDelta, amountDelta, realizedPnl, null);
    }

    /** 결제 기준 매도는 holding_interest 기대값을 받는다(K3). */
    private void assertPosting(String tradeRef, String basis, long closeRunId, long quantityDelta, long amountDelta,
                               Long realizedPnl, Long holdingInterest) {
        Map<String, Object> p = activePosting(tradeRef, basis);
        assertThat(asLong(p, "QUANTITY_DELTA")).as("%s %s quantity_delta", tradeRef, basis).isEqualTo(quantityDelta);
        assertThat(asLong(p, "AMOUNT_DELTA")).as("%s %s amount_delta", tradeRef, basis).isEqualTo(amountDelta);
        if (realizedPnl == null) {
            assertThat(p.get("REALIZED_PNL")).as("%s %s realized_pnl", tradeRef, basis).isNull();
        } else {
            assertThat(asLong(p, "REALIZED_PNL")).as("%s %s realized_pnl", tradeRef, basis).isEqualTo(realizedPnl);
        }
        assertThat(asLong(p, "CLOSE_EXECUTION_ID")).isEqualTo(closeRunId);
        assertThat(p.get("POSTING_KIND")).isEqualTo("NORMAL");
        assertThat(p.get("ROLLED_BACK_BY")).isNull();
        // K3: 결제 기준 매도만 값, 매수·체결 기준은 NULL
        if (holdingInterest == null) {
            assertThat(p.get("HOLDING_INTEREST")).as("%s %s holding_interest", tradeRef, basis).isNull();
        } else {
            assertThat(asLong(p, "HOLDING_INTEREST")).as("%s %s holding_interest", tradeRef, basis)
                    .isEqualTo(holdingInterest);
        }
    }

    private void assertTradeAmounts(String tradeRef, long accruedInterest, long settlementAmount) throws Exception {
        DocumentContext trade = getJson("/api/trades/{id}", tradeIdOf(tradeRef));
        assertThat(((Number) trade.read("$.accruedInterest")).longValue()).as("%s accruedInterest", tradeRef)
                .isEqualTo(accruedInterest);
        assertThat(((Number) trade.read("$.settlementAmount")).longValue()).as("%s settlementAmount", tradeRef)
                .isEqualTo(settlementAmount);
    }

    private List<String> snapshotApi(String date, String basis) throws Exception {
        List<Map<String, Object>> items = getJson("/api/snapshots?date={d}&basis={b}", date, basis).read("$");
        assertThat(items).allSatisfy(item -> assertThat(item.get("bizDate")).isEqualTo(date));
        return items.stream().map(i -> positionLine(i) + "|" + ((Number) i.get("accruedInterest")).longValue()
                + "|" + ((Number) i.get("closeRunId")).longValue()).toList();
    }

    private static String snapshotLine(long portfolioId, long bondId, String basis, long quantity, long book,
                                       String avg, long accrued, long closeRunId) {
        return portfolioId + "|" + bondId + "|" + basis + "|" + quantity + "|" + book + "|" + avg + "|" + accrued
                + "|" + closeRunId;
    }

    static String positionLine(Map<String, Object> item) {
        return ((Number) item.get("portfolioId")).longValue() + "|" + ((Number) item.get("bondId")).longValue() + "|"
                + item.get("basis") + "|" + ((Number) item.get("quantity")).longValue() + "|"
                + ((Number) item.get("bookAmount")).longValue() + "|" + item.get("avgAcquiredDate");
    }

    private void assertSteps(long runId, String... expectedOrder) throws Exception {
        List<Map<String, Object>> steps = getJson("/api/close-runs/{id}/steps", runId).read("$");
        assertThat(steps.stream().map(s -> (String) s.get("stepName")).distinct().toList())
                .containsExactly(expectedOrder);
        assertThat(steps).allSatisfy(s -> assertThat(s.get("status")).isEqualTo("COMPLETED"));
    }

    private Map<String, Object> inv03Check(String date, String basis) throws Exception {
        List<Map<String, Object>> checks = reconciliation(date, basis).read("$.checks[?(@.id == 'INV-03')]");
        assertThat(checks).hasSize(1);
        return checks.get(0);
    }
}
