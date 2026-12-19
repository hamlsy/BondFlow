package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 결정적 정렬(S-ORD-01). 손계산: docs/conventions/golden-cases.md "S-ORD-01".
 * 반영 순서는 (portfolio_id, bond_id, trade_date, trade_ref)이고 trade_id(채번 순서)는 쓰지 않는다(B8).
 * 필수 테스트 6: INV-07.
 *
 * <p>매수·매도·매수 순서가 바뀌면 이동평균 결과가 달라지는 거래를 골랐다. trade_id 순으로 반영하면 역순 입력에서
 * A·X 장부금액이 42,989,506원이 되어 손계산 42,868,086원과 달라진다.
 */
@DisplayName("결정적 정렬 S-ORD-01")
class DeterministicOrderIntegrationTest extends CloseIntegrationTestBase {

    private void enter(String ref) throws Exception {
        switch (ref) {
            case "O-1" -> enterTrade("O-1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 30_000_000L, "10050.000");
            case "O-2" -> enterTrade("O-2", PORTFOLIO_A, BOND_X, "SELL", D1, "T0", 7_000_000L, "10100.000");
            case "O-3" -> enterTrade("O-3", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 20_000_000L, "9876.543");
            case "O-4" -> enterTrade("O-4", PORTFOLIO_B, BOND_Y, "BUY", D1, "T1", 5_000_000L, "10000.000");
            default -> throw new IllegalArgumentException(ref);
        }
    }

    static List<Row> expectedExecutionRows() {
        return List.of(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 43_000_000L, 42_868_086L, "2026-01-02"),
                Row.of(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-02"));
    }

    static List<Row> expectedSettlementRows() {
        return List.of(Row.of(PORTFOLIO_A, BOND_X, SETTLEMENT, 43_000_000L, 42_868_086L, "2026-01-02"));
    }

    private record Outcome(String executionHash, String settlementHash, Map<String, String> postings) {
    }

    private Outcome closeWithInputOrder(String... refs) throws Exception {
        for (String ref : refs) {
            enter(ref);
        }
        closeExecutionDay(D1);
        runCloseExpectCompleted(D1, SETTLEMENT);
        Map<String, String> postings = new TreeMap<>();
        jdbc.query("""
                SELECT t.trade_ref, tp.basis, tp.quantity_delta, tp.amount_delta, tp.realized_pnl
                  FROM trade_posting tp JOIN trade_intake t ON t.trade_id = tp.trade_id
                 WHERE tp.posting_status = 'ACTIVE'
                """, rs -> {
            postings.put(rs.getString(1) + "/" + rs.getString(2),
                    rs.getLong(3) + "|" + rs.getLong(4) + "|" + rs.getString(5));
        });
        return new Outcome(stateHash(EXECUTION, D1), stateHash(SETTLEMENT, D1), postings);
    }

    // 필수 테스트 6, INV-07, B8
    @Test
    @DisplayName("INV-07: 같은 거래를 정순·역순으로 입력해도 체결·결제 상태 해시와 반영 행이 같고, 손계산(A·X 43,000,000 / 42,868,086원)과 일치")
    void inputOrderDoesNotChangeResult() throws Exception {
        Outcome forward = closeWithInputOrder("O-1", "O-2", "O-3", "O-4");
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(expectedExecutionRows());
        assertThat(positions(SETTLEMENT)).containsExactlyElementsOf(expectedSettlementRows());

        resetDatabase();
        Outcome reverse = closeWithInputOrder("O-4", "O-3", "O-2", "O-1");
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(expectedExecutionRows());

        assertThat(forward.executionHash()).isEqualTo(ExpectedStateHash.of(expectedExecutionRows()));
        assertThat(forward.settlementHash()).isEqualTo(ExpectedStateHash.of(expectedSettlementRows()));
        assertThat(reverse).isEqualTo(forward);
        // 매도 O-2: 장부 감소분 floor(30,150,000 × 7/30) = 7,035,000, 매매손익 35,000 (체결·결제 기준 모두 같은 순서)
        assertThat(forward.postings()).containsEntry("O-2/EXECUTION", "-7000000|-7035000|35000")
                .containsEntry("O-2/SETTLEMENT", "-7000000|-7035000|35000")
                .containsEntry("O-3/EXECUTION", "20000000|19753086|null");
    }
}
