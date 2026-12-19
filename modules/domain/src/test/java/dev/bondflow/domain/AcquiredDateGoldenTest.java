package dev.bondflow.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 가중평균 취득일 골든 케이스(J4, B4). 기대값과 손계산: docs/conventions/golden-cases.md "G-AQ".
 * 2주차 POSITION.avg_acquired_date 갱신 규칙이며 상태 해시(B11)에 들어간다. DB 없이 돈다.
 *
 * <p>규칙: 수량 0에서 매수하면 기준일. 보유 중 추가 매수는
 * 기존 날짜 + floor((기준일 − 기존 날짜)의 일수 × 매수 수량 / 매수 후 수량)일. 매도는 날짜를 바꾸지 않고, 남은 수량 0이면 null.
 */
class AcquiredDateGoldenTest {

    static final LocalDate D0102 = LocalDate.of(2026, 1, 2);
    static final LocalDate D0103 = LocalDate.of(2026, 1, 3);
    static final LocalDate D0104 = LocalDate.of(2026, 1, 4);
    static final LocalDate D0105 = LocalDate.of(2026, 1, 5);

    @Test
    @DisplayName("G-AQ-01 첫 매수(수량 0 → 30,000,000): 취득일 = 기준일 2026-01-02")
    void firstBuyTakesBasisDate() {
        assertEquals(D0102, AcquiredDate.afterBuy(null, 0L, D0102, 30_000_000L));
    }

    @Test
    @DisplayName("G-AQ-02 추가 매수 절사: 3일 × 20,000,000 / 43,000,000 = 1.395일 → 1일, 2026-01-02 + 1 = 2026-01-03")
    void additionalBuyTruncatesDays() {
        assertEquals(D0103, AcquiredDate.afterBuy(D0102, 23_000_000L, D0105, 20_000_000L));
    }

    @Test
    @DisplayName("G-AQ-03 같은 날 추가 매수: 일수 0 → 날짜 그대로 2026-01-02")
    void sameDayBuyKeepsDate() {
        assertEquals(D0102, AcquiredDate.afterBuy(D0102, 30_000_000L, D0102, 20_000_000L));
    }

    @Test
    @DisplayName("G-AQ-04 전량 매도 뒤 남은 수량 0 → null")
    void sellToZeroClearsDate() {
        assertNull(AcquiredDate.afterSell(D0103, 0L));
    }

    @Test
    @DisplayName("G-AQ-05 일부 매도 뒤 수량이 남으면 날짜를 바꾸지 않는다 (2026-01-03 유지)")
    void partialSellKeepsDate() {
        assertEquals(D0103, AcquiredDate.afterSell(D0103, 23_000_000L));
    }

    @Test
    @DisplayName("G-AQ-06 나누어떨어지는 추가 매수: 3일 × 20,000,000 / 30,000,000 = 2일 정확, 2026-01-04")
    void exactDivisionNoTruncation() {
        assertEquals(D0104, AcquiredDate.afterBuy(D0102, 10_000_000L, D0105, 20_000_000L));
    }

    @Test
    @DisplayName("G-AQ-07 월·연도·윤년 2월을 넘는 추가 매수: 91일 × 30,000,000 / 40,000,000 = 68.25 → 68일, 2027-12-01 + 68 = 2028-02-07")
    void crossesYearAndLeapFebruary() {
        assertEquals(LocalDate.of(2028, 2, 7),
                AcquiredDate.afterBuy(LocalDate.of(2027, 12, 1), 10_000_000L, LocalDate.of(2028, 3, 1), 30_000_000L));
    }

    @Test
    @DisplayName("G-AQ-08 매수 전 수량이 0이면 남아 있는 옛 날짜를 무시하고 기준일을 쓴다")
    void zeroQuantityIgnoresStaleDate() {
        assertEquals(D0105, AcquiredDate.afterBuy(LocalDate.of(2025, 12, 1), 0L, D0105, 10_000_000L));
    }

    @Test
    @DisplayName("G-AQ-09 큰 수량에서도 long 오버플로 없이 계산: 365일 × 1e17 / 1e18 = 36.5 → 36일")
    void largeQuantitiesDoNotOverflow() {
        LocalDate current = LocalDate.of(2026, 1, 1);
        LocalDate basis = LocalDate.of(2027, 1, 1); // 365일 뒤
        assertEquals(LocalDate.of(2026, 2, 6),
                AcquiredDate.afterBuy(current, 900_000_000_000_000_000L, basis, 100_000_000_000_000_000L));
    }

    @Test
    @DisplayName("G-ERR-05 매수 수량이 0 이하이면 IllegalArgumentException")
    void rejectsNonPositiveBuyQuantity() {
        assertThrows(IllegalArgumentException.class, () -> AcquiredDate.afterBuy(D0102, 10_000_000L, D0105, 0L));
    }

    @Test
    @DisplayName("G-ERR-06 수량이 음수이면 IllegalArgumentException (매수 전 수량, 매도 뒤 수량)")
    void rejectsNegativeQuantity() {
        assertThrows(IllegalArgumentException.class, () -> AcquiredDate.afterBuy(D0102, -10_000L, D0105, 10_000L));
        assertThrows(IllegalArgumentException.class, () -> AcquiredDate.afterSell(D0102, -10_000L));
    }
}
