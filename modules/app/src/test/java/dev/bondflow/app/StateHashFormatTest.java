package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * B11 상태 해시 형식(구현 계약) 고정. DB 없이 돈다.
 * 기대 해시는 테스트 코드가 아니라 셸 {@code printf '...' | sha256sum}으로 따로 구한 값이다
 * (docs/conventions/golden-cases.md "B11 상태 해시"). 테스트 헬퍼가 형식을 잘못 만들면 여기서 깨진다.
 */
@DisplayName("B11 상태 해시 형식")
class StateHashFormatTest {

    static final long A = OracleIntegrationTestBase.PORTFOLIO_A;
    static final long B = OracleIntegrationTestBase.PORTFOLIO_B;
    static final long X = OracleIntegrationTestBase.BOND_X;
    static final long Y = OracleIntegrationTestBase.BOND_Y;

    @Test
    @DisplayName("행 문자열: portfolio|bond|basis|quantity|book|YYYY-MM-DD + LF, 취득일 NULL은 빈 문자열")
    void lineFormat() {
        assertThat(Row.of(A, X, "EXECUTION", 43_000_000L, 42_916_654L, "2026-01-02").line())
                .isEqualTo("9200001|9300001|EXECUTION|43000000|42916654|2026-01-02\n");
        assertThat(Row.of(A, X, "EXECUTION", 0L, 0L, null).line())
                .isEqualTo("9200001|9300001|EXECUTION|0|0|\n");
    }

    @Test
    @DisplayName("행이 없으면 빈 입력의 SHA-256(e3b0c442…)")
    void emptyHash() {
        assertThat(ExpectedStateHash.of(List.of())).isEqualTo(ExpectedStateHash.EMPTY);
    }

    @Test
    @DisplayName("H-EXEC-0102: S-FLOW-01 체결 마감 2026-01-02 뒤 EXECUTION 잔고 3행의 해시 = sha256sum 값")
    void flowExecutionHash() {
        assertThat(ExpectedStateHash.of(
                Row.of(A, X, "EXECUTION", 43_000_000L, 42_916_654L, "2026-01-02"),
                Row.of(B, X, "EXECUTION", 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(B, Y, "EXECUTION", 5_000_000L, 5_000_000L, "2026-01-02")))
                .isEqualTo("bf5fb8920ab0d7c50d9c5c68e59bc39c68aaec80a7aef20fba7ac5587951a26d");
    }

    @Test
    @DisplayName("입력 순서를 섞어도 (portfolio_id, bond_id, basis) 순으로 정렬해 같은 해시")
    void orderIndependent() {
        assertThat(ExpectedStateHash.of(
                Row.of(B, Y, "EXECUTION", 5_000_000L, 5_000_000L, "2026-01-02"),
                Row.of(A, X, "EXECUTION", 43_000_000L, 42_916_654L, "2026-01-02"),
                Row.of(B, X, "EXECUTION", 10_000_000L, 10_150_000L, "2026-01-02")))
                .isEqualTo("bf5fb8920ab0d7c50d9c5c68e59bc39c68aaec80a7aef20fba7ac5587951a26d");
    }

    @Test
    @DisplayName("H-SETL-0102·H-SETL-0105: 결제 기준 해시 = sha256sum 값 (취득일 2026-01-03 포함)")
    void flowSettlementHashes() {
        assertThat(ExpectedStateHash.of(
                Row.of(A, X, "SETTLEMENT", 23_000_000L, 23_115_000L, "2026-01-02"),
                Row.of(B, X, "SETTLEMENT", 10_000_000L, 10_150_000L, "2026-01-02")))
                .isEqualTo("37854ee38298f9640cf53f0380494401c32b1ba8d60092be58a2fefb92b270a4");
        assertThat(ExpectedStateHash.of(
                Row.of(A, X, "SETTLEMENT", 43_000_000L, 42_868_086L, "2026-01-03"),
                Row.of(B, X, "SETTLEMENT", 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(B, Y, "SETTLEMENT", 5_000_000L, 5_000_000L, "2026-01-05")))
                .isEqualTo("ce3d1b8f1fb1e1786ef6dc8c54376f483716b7804a0aa6c12a9a85a94bc21563");
    }

    @Test
    @DisplayName("H-B-EXEC: 포트폴리오 B 체결 기준 2행의 해시, H-ZERO: 수량 0 행 1개의 해시 = sha256sum 값")
    void portfolioAndZeroRowHashes() {
        assertThat(ExpectedStateHash.of(
                Row.of(B, X, "EXECUTION", 10_000_000L, 10_150_000L, "2026-01-02"),
                Row.of(B, Y, "EXECUTION", 5_000_000L, 5_000_000L, "2026-01-02")))
                .isEqualTo("d675abef7b67db6cc790216fbee2db73a256403f7009295fe14c3cba6353d930");
        assertThat(ExpectedStateHash.of(Row.of(A, X, "EXECUTION", 0L, 0L, null)))
                .isEqualTo("976403f4fe66a692014292108593f9d3dc7a3dccc8b6540c570756a073d99d5b");
    }
}
