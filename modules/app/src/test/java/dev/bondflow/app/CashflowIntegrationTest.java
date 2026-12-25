package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 이표·만기 상환·보유기간 이자 통합(S-CF-01). 손계산: docs/conventions/golden-cases.md "S-CF-01".
 * 필수 테스트 9: INV-14(이표일·만기일 반영이 골든 값과 일치하고 INV-01·02 유지), INV-03도 매일 확인.
 *
 * <p>근거: B5·K4(상환 두 기준, 원금 = 수량, 손익 = 원금 − 장부), B6(이표 기준수량 = 직전 영업일 SETTLEMENT 스냅샷),
 * H1(이표는 결제 마감만), K1(지급일 = payment_date, 만기 휴일이면 다음 영업일), K3(보유기간 이자는 결제 기준 매도만).
 */
@DisplayName("이표·만기 상환 S-CF-01 (INV-14)")
class CashflowIntegrationTest extends CashflowIntegrationTestBase {

    private void enterDay1() throws Exception {
        enterTrade("CF-1", PORTFOLIO_A, BOND_F, "BUY", D1, "T0", 10_000_000L, "9990.000");
        enterTrade("CF-2", PORTFOLIO_A, BOND_C, "BUY", D1, "T0", 20_000_000L, "10000.000");
        enterTrade("CF-3", PORTFOLIO_B, BOND_C, "BUY", D1, "T1", 10_000_000L, "10010.000");
        enterTrade("CF-4", PORTFOLIO_B, BOND_Z, "BUY", D1, "T0", 5_000_000L, "9900.000");
    }

    private Map<String, Object> posting(String ref, String basis) {
        return activePosting(ref, basis);
    }

    // 필수 테스트 9, INV-14, INV-01·02·03, K1, K3, K4, B6
    @Test
    @DisplayName("INV-14: D1~D3 두 기준 마감에서 휴일 만기 상환(F, 01-05), 마지막 이표 + 원금, 정기 이표(C, 직전 스냅샷 기준), 할인채 만기(Z)가 손계산과 같고 매일 대사 통과")
    void couponsAndRedemptionsMatchHandCalculation() throws Exception {
        // ---- D1: 만기일 2026-01-04(일)은 업무일이 아니므로 아직 상환 없음 (K1)
        enterDay1();
        closeBothBases(D1);
        assertThat(activeCashflows()).isEmpty();
        assertReconciliationPassed(D1, EXECUTION);
        assertReconciliationPassed(D1, SETTLEMENT);
        // J5 스냅샷 경과이자 D1: F seq4(07-04~01-04, 184일) 182일, C seq1(07-06~01-06, 184일) 180일, 할인채 0
        assertThat(snapshotAccrued(D1, EXECUTION)).containsExactly(
                accrued(PORTFOLIO_A, BOND_C, 20_000_000L, 293_478L),
                accrued(PORTFOLIO_A, BOND_F, 10_000_000L, 197_826L),
                accrued(PORTFOLIO_B, BOND_C, 10_000_000L, 146_739L),
                accrued(PORTFOLIO_B, BOND_Z, 5_000_000L, 0L));
        assertThat(snapshotAccrued(D1, SETTLEMENT)).containsExactly(
                accrued(PORTFOLIO_A, BOND_C, 20_000_000L, 293_478L),
                accrued(PORTFOLIO_A, BOND_F, 10_000_000L, 197_826L),
                accrued(PORTFOLIO_B, BOND_Z, 5_000_000L, 0L));

        // ---- D2 (2026-01-05): F 지급일. CF-5 A가 C 5,000,000 T0 매도
        enterTrade("CF-5", PORTFOLIO_A, BOND_C, "SELL", D2, "T0", 5_000_000L, "10020.000");
        closeExecutionDay(D2);
        // 체결 기준: F 상환만 (이표는 결제 기준만)
        assertThat(activeCashflows()).containsExactly(
                redemption(PORTFOLIO_A, BOND_F, 4, EXECUTION, "2026-01-05", 10_000_000L, 9_990_000L));
        assertThat(positions(EXECUTION, PORTFOLIO_A)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_C, EXECUTION, 15_000_000L, 15_000_000L, "2026-01-02"),
                zero(PORTFOLIO_A, BOND_F, EXECUTION));
        assertThat(holdingSummary(BOND_F, EXECUTION)).isZero();
        assertThat(asLong(posting("CF-5", EXECUTION), "REALIZED_PNL")).isEqualTo(10_000L);
        assertThat(posting("CF-5", EXECUTION).get("HOLDING_INTEREST")).isNull();
        assertReconciliationPassed(D2, EXECUTION);

        runCloseExpectCompleted(D2, SETTLEMENT);
        // 결제 기준: CF-3(T1) 결제, CF-5 결제(보유기간 이자 1,232), F 마지막 이표 200,000 + 상환
        assertThat(asLong(posting("CF-5", SETTLEMENT), "REALIZED_PNL")).isEqualTo(10_000L);
        assertThat(asLong(posting("CF-5", SETTLEMENT), "HOLDING_INTEREST")).isEqualTo(1_232L);
        assertThat(posting("CF-3", SETTLEMENT).get("HOLDING_INTEREST")).isNull();
        assertThat(activeCashflows()).containsExactly(
                coupon(PORTFOLIO_A, BOND_F, 4, "2026-01-05", 10_000_000L, 200_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, EXECUTION, "2026-01-05", 10_000_000L, 9_990_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, SETTLEMENT, "2026-01-05", 10_000_000L, 9_990_000L));
        assertThat(positions(SETTLEMENT)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_C, SETTLEMENT, 15_000_000L, 15_000_000L, "2026-01-02"),
                zero(PORTFOLIO_A, BOND_F, SETTLEMENT),
                Row.of(PORTFOLIO_B, BOND_C, SETTLEMENT, 10_000_000L, 10_010_000L, "2026-01-05"),
                Row.of(PORTFOLIO_B, BOND_Z, SETTLEMENT, 5_000_000L, 4_950_000L, "2026-01-02"));
        assertThat(holdingSummary(BOND_F, SETTLEMENT)).isZero();
        assertReconciliationPassed(D2, SETTLEMENT);
        // J5 D2(01-05): C seq1 183일. F는 수량 0이고 01-05가 속한 기간도 없음(seq4 끝 01-04) → 0
        assertThat(snapshotAccrued(D2, EXECUTION)).containsExactly(
                accrued(PORTFOLIO_A, BOND_C, 15_000_000L, 223_777L),
                accrued(PORTFOLIO_A, BOND_F, 0L, 0L),
                accrued(PORTFOLIO_B, BOND_C, 10_000_000L, 149_184L),
                accrued(PORTFOLIO_B, BOND_Z, 5_000_000L, 0L));
        assertThat(snapshotAccrued(D2, SETTLEMENT)).containsExactly(
                accrued(PORTFOLIO_A, BOND_C, 15_000_000L, 223_777L),
                accrued(PORTFOLIO_A, BOND_F, 0L, 0L),
                accrued(PORTFOLIO_B, BOND_C, 10_000_000L, 149_184L),
                accrued(PORTFOLIO_B, BOND_Z, 5_000_000L, 0L));

        // ---- D3 (2026-01-06): C 이표일, Z 만기. 지급일 당일 A 매도·B 매수 (이표 기준수량에 들어가지 않음)
        enterTrade("CF-8", PORTFOLIO_B, BOND_C, "BUY", D3, "T0", 5_000_000L, "10000.000");
        enterTrade("CF-7", PORTFOLIO_A, BOND_C, "SELL", D3, "T0", 5_000_000L, "10030.000");
        closeBothBases(D3);

        assertThat(asLong(posting("CF-7", SETTLEMENT), "REALIZED_PNL")).isEqualTo(15_000L);
        // 결제일 2026-01-06은 회차 2(2026-01-06~)에 속해 시작일 = 결제일 → 0일
        assertThat(asLong(posting("CF-7", SETTLEMENT), "HOLDING_INTEREST")).isZero();
        assertThat(posting("CF-7", EXECUTION).get("HOLDING_INTEREST")).isNull();

        assertThat(activeCashflows()).containsExactly(
                coupon(PORTFOLIO_A, BOND_C, 1, "2026-01-06", 15_000_000L, 225_000L),
                coupon(PORTFOLIO_A, BOND_F, 4, "2026-01-05", 10_000_000L, 200_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, EXECUTION, "2026-01-05", 10_000_000L, 9_990_000L),
                redemption(PORTFOLIO_A, BOND_F, 4, SETTLEMENT, "2026-01-05", 10_000_000L, 9_990_000L),
                coupon(PORTFOLIO_B, BOND_C, 1, "2026-01-06", 10_000_000L, 150_000L),
                redemption(PORTFOLIO_B, BOND_Z, 1, EXECUTION, "2026-01-06", 5_000_000L, 4_950_000L),
                redemption(PORTFOLIO_B, BOND_Z, 1, SETTLEMENT, "2026-01-06", 5_000_000L, 4_950_000L));

        List<Row> execRows = List.of(
                Row.of(PORTFOLIO_A, BOND_C, EXECUTION, 10_000_000L, 10_000_000L, "2026-01-02"),
                zero(PORTFOLIO_A, BOND_F, EXECUTION),
                Row.of(PORTFOLIO_B, BOND_C, EXECUTION, 15_000_000L, 15_010_000L, "2026-01-03"),
                zero(PORTFOLIO_B, BOND_Z, EXECUTION));
        List<Row> settleRows = List.of(
                Row.of(PORTFOLIO_A, BOND_C, SETTLEMENT, 10_000_000L, 10_000_000L, "2026-01-02"),
                zero(PORTFOLIO_A, BOND_F, SETTLEMENT),
                Row.of(PORTFOLIO_B, BOND_C, SETTLEMENT, 15_000_000L, 15_010_000L, "2026-01-05"),
                zero(PORTFOLIO_B, BOND_Z, SETTLEMENT));
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(execRows);
        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(settleRows);
        assertThat(snapshots(D3, EXECUTION)).containsExactlyElementsOf(execRows);
        assertThat(snapshots(D3, SETTLEMENT)).containsExactlyElementsOf(settleRows);
        // J5 D3(01-06 = C 지급일): 지급일 당일은 새 기간 seq2(01-06~)에 속해 0일 → 0. F·Z는 수량 0
        for (String basis : List.of(EXECUTION, SETTLEMENT)) {
            assertThat(snapshotAccrued(D3, basis)).as(basis).containsExactly(
                    accrued(PORTFOLIO_A, BOND_C, 10_000_000L, 0L),
                    accrued(PORTFOLIO_A, BOND_F, 0L, 0L),
                    accrued(PORTFOLIO_B, BOND_C, 15_000_000L, 0L),
                    accrued(PORTFOLIO_B, BOND_Z, 0L, 0L));
        }
        assertThat(holdingSummary(BOND_C, EXECUTION)).isEqualTo(25_000_000L);
        assertThat(holdingSummary(BOND_C, SETTLEMENT)).isEqualTo(25_000_000L);
        assertThat(holdingSummary(BOND_Z, EXECUTION)).isZero();
        assertThat(holdingSummary(BOND_Z, SETTLEMENT)).isZero();

        assertThat(assertReconciliationPassed(D3, EXECUTION)).isEqualTo(ExpectedStateHash.of(execRows));
        assertThat(assertReconciliationPassed(D3, SETTLEMENT)).isEqualTo(ExpectedStateHash.of(settleRows));
        // K4: 마감은 채권 상태를 바꾸지 않는다
        assertThat(jdbc.queryForObject("SELECT status FROM bond_instrument WHERE bond_id = ?", String.class, BOND_Z))
                .isEqualTo("ACTIVE");
        assertNoNegativePositions();
    }

    // B6: 기준수량 0이면 행 없음, 지급일 당일 거래는 기준수량에 들어가지 않음
    @Test
    @DisplayName("이표 기준수량: 직전 영업일 결제 스냅샷 수량 0인 A는 지급일 당일 T0로 6,000,000을 사도 이표 행 없음, B는 전날 스냅샷 4,000,000으로 60,000원")
    void couponBaseQuantityUsesPreviousSettlementSnapshot() throws Exception {
        enterTrade("CQ-1", PORTFOLIO_A, BOND_C, "BUY", D1, "T0", 10_000_000L, "10000.000");
        closeBothBases(D1);
        enterTrade("CQ-2", PORTFOLIO_A, BOND_C, "SELL", D2, "T0", 10_000_000L, "10000.000");
        enterTrade("CQ-3", PORTFOLIO_B, BOND_C, "BUY", D2, "T0", 4_000_000L, "10000.000");
        closeBothBases(D2);
        assertThat(snapshots(D2, SETTLEMENT)).contains(zero(PORTFOLIO_A, BOND_C, SETTLEMENT));

        enterTrade("CQ-4", PORTFOLIO_A, BOND_C, "BUY", D3, "T0", 6_000_000L, "10000.000");
        closeBothBases(D3);

        // B: D2 스냅샷 4,000,000 × 0.03 / 2 = 60,000. A: D2 스냅샷 0 → 행 없음(D3 매수 6,000,000은 무관)
        assertThat(activeCashflows()).containsExactly(
                coupon(PORTFOLIO_B, BOND_C, 1, "2026-01-06", 4_000_000L, 60_000L));
        assertReconciliationPassed(D3, SETTLEMENT);
    }

    // K2: settlement_date ≥ 만기일 또는 trade_date ≥ 만기일이면 BOND_MATURED
    @Test
    @DisplayName("K2: 만기 F(2026-01-04)를 D1에 T1(결제 01-05 ≥ 만기)로 사면 BOND_MATURED 보류, T0(결제 01-02)는 통과. D2(체결일 ≥ 만기) 거래도 보류")
    void bondMaturedCoversSettlementDate() throws Exception {
        long t1Buy = enterTrade("K2-A", PORTFOLIO_A, BOND_F, "BUY", D1, "T1", 1_000_000L, "10000.000");
        enterTrade("K2-B", PORTFOLIO_B, BOND_F, "BUY", D1, "T0", 1_000_000L, "10000.000");
        closeIntake(D1);
        com.jayway.jsonpath.DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        List<Map<String, Object>> errors = precheckErrors(runId);
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("ruleName")).isEqualTo("BOND_MATURED");
        assertThat(((Number) errors.get(0).get("tradeId")).longValue()).isEqualTo(t1Buy);
        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("HELD");
        assertThat(portfolioResult(runId, PORTFOLIO_B).get("status")).isEqualTo("COMPLETED");
        assertThat(positions(EXECUTION)).containsExactly(
                Row.of(PORTFOLIO_B, BOND_F, EXECUTION, 1_000_000L, 1_000_000L, "2026-01-02"));

        // O1 정정으로 A의 거래를 취소하고 D1 마감을 끝낸 뒤, D2(체결일 2026-01-05 ≥ 만기)에 F를 사면 보류
        cancelTrade(t1Buy, "만기 채권 정정").andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        runPartialClose(D1, EXECUTION, PORTFOLIO_A);
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        long d2Buy = enterTrade("K2-C", PORTFOLIO_A, BOND_F, "BUY", D2, "T0", 1_000_000L, "10000.000");
        closeIntake(D2);
        long runD2 = ((Number) runClose(D2, EXECUTION).read("$.closeRunId")).longValue();
        assertThat(precheckErrors(runD2)).extracting(e -> e.get("ruleName") + "|" + ((Number) e.get("tradeId")).longValue())
                .containsExactly("BOND_MATURED|" + d2Buy);
        assertNoNegativePositions();
    }
}
