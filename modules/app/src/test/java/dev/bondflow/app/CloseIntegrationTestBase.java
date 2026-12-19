package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 2주차 마감 통합 테스트 공용 시나리오. 손계산: docs/conventions/golden-cases.md "2주차 마감 시나리오".
 *
 * <p>날짜: 2026-01-02(금)은 캘린더 첫 영업일이라 직전 영업일 조건(Q8)의 예외다. 다음 영업일은 2026-01-05(월),
 * 그다음은 2026-01-06(화). 채권 X(3.5%, 반기, 이자기간 2025-09-15~2026-03-15, 181일),
 * 채권 Y(3.0%, 반기, 이자기간 2025-12-10~2026-06-10, 182일), face_unit 10,000.
 */
abstract class CloseIntegrationTestBase extends OracleIntegrationTestBase {

    static final String D1 = "2026-01-02";
    static final String D2 = "2026-01-05";
    static final String D3 = "2026-01-06";

    // ---------------- S-FLOW-01 ----------------

    /**
     * S-FLOW-01 거래 5건을 D1에 입력한다. 입력 순서는 결정적 정렬과 다르게 섞었다.
     * <pre>
     * N-A1 A X BUY  T0 30,000,000 @10050.000   N-A2 A X BUY T1 20,000,000 @9876.543
     * N-A3 A X SELL T0  7,000,000 @10100.000   N-B1 B Y BUY T1  5,000,000 @10000.000
     * N-B2 B X BUY  T0 10,000,000 @10150.000
     * </pre>
     */
    protected void enterFlowTrades() throws Exception {
        enterTrade("N-B2", PORTFOLIO_B, BOND_X, "BUY", D1, "T0", 10_000_000L, "10150.000");
        enterTrade("N-A3", PORTFOLIO_A, BOND_X, "SELL", D1, "T0", 7_000_000L, "10100.000");
        enterTrade("N-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 30_000_000L, "10050.000");
        enterTrade("N-B1", PORTFOLIO_B, BOND_Y, "BUY", D1, "T1", 5_000_000L, "10000.000");
        enterTrade("N-A2", PORTFOLIO_A, BOND_X, "BUY", D1, "T1", 20_000_000L, "9876.543");
    }

    /** S-FLOW-01 체결 마감 D1 뒤 EXECUTION 잔고. */
    static List<Row> flowExecutionRows() {
        return List.of(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 43_000_000L, 43_392_664L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_X, EXECUTION, 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02"));
    }

    /** S-FLOW-01 결제 마감 D1 뒤 SETTLEMENT 잔고. */
    static List<Row> flowSettlementRowsD1() {
        return List.of(
                Row.of(PORTFOLIO_A, BOND_X, SETTLEMENT, 23_000_000L, 23_115_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_X, SETTLEMENT, 10_000_000L, 10_150_000L, "2026-01-02"));
    }

    /** S-FLOW-01 결제 마감 D2 뒤 SETTLEMENT 잔고. A·X 취득일 2026-01-02 + floor(3 × 20/43) = 2026-01-03. */
    static List<Row> flowSettlementRowsD2() {
        return List.of(
                Row.of(PORTFOLIO_A, BOND_X, SETTLEMENT, 43_000_000L, 42_868_086L, "2026-01-03"),
                Row.of(PORTFOLIO_B, BOND_X, SETTLEMENT, 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, SETTLEMENT, 5_000_000L, 5_000_000L, "2026-01-05"));
    }

    /** sha256sum으로 따로 구한 값(golden-cases.md H-EXEC-0102). */
    static final String H_EXEC_0102 = "f025089fc22d54090308bac6bb6c4d3403a160d96249b32060c0cb5a900fb8d2";
    static final String H_SETL_0102 = "37854ee38298f9640cf53f0380494401c32b1ba8d60092be58a2fefb92b270a4";
    static final String H_SETL_0105 = "ce3d1b8f1fb1e1786ef6dc8c54376f483716b7804a0aa6c12a9a85a94bc21563";
    static final String H_B_EXEC = "d675abef7b67db6cc790216fbee2db73a256403f7009295fe14c3cba6353d930";

    // ---------------- S-ISO (INV-06, INV-11) ----------------

    /** 포트폴리오 B의 거래 2건(S-ISO B 부분). B 결과는 S-FLOW-01의 B와 같다. */
    protected void enterIsolationTradesForB() throws Exception {
        enterTrade("I-B1", PORTFOLIO_B, BOND_Y, "BUY", D1, "T1", 5_000_000L, "10000.000");
        enterTrade("I-B2", PORTFOLIO_B, BOND_X, "BUY", D1, "T0", 10_000_000L, "10150.000");
    }

    /** S-ISO B의 체결 기준 잔고 = H_B_EXEC 행. */
    static List<Row> isolationBExecutionRows() {
        return List.of(
                Row.of(PORTFOLIO_B, BOND_X, EXECUTION, 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02"));
    }

    /** INV-17: 어떤 마감 뒤에도 음수 잔고 0. */
    protected void assertNoNegativePositions() {
        assertThat(negativePositionCount()).as("음수 POSITION 행").isZero();
    }
}
