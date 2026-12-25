package dev.bondflow.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 이표·만기(G-CF)와 보유기간 이자(G-HI) 골든 케이스. 기대값과 손계산: docs/conventions/golden-cases.md "G-CF", "G-HI".
 * 근거: B3(이표 금액 일정), B5(할인채), B6(이표 기준수량), K3(보유기간 이자), K4(상환 원금). DB 없이 돈다.
 */
class CashflowGoldenTest {

    static final BigDecimal R0300 = new BigDecimal("0.030");
    static final BigDecimal R0400 = new BigDecimal("0.040");

    // ---------------- G-CF ----------------

    @Test
    @DisplayName("G-CF-01 정기 이표(분기, 절사): 12,340,000 × 0.0275 / 4 = 84,837.5 → 84,837원")
    void regularCouponTruncates() {
        assertEquals(84_837L, CouponAmount.of(12_340_000L, new BigDecimal("0.0275"), 4));
    }

    @Test
    @DisplayName("G-CF-01b 정기 이표(반기, 나누어떨어짐): 15,000,000 × 0.03 / 2 = 225,000원")
    void regularCouponExact() {
        assertEquals(225_000L, CouponAmount.of(15_000_000L, R0300, 2));
    }

    @Test
    @DisplayName("G-CF-02 이표채 만기: 마지막 이표 10,000,000 × 0.04 / 2 = 200,000원 + 원금 10,000,000원(액면 100%), 장부 9,990,000이면 상환손익 10,000원")
    void finalCouponPlusPrincipal() {
        long coupon = CouponAmount.of(10_000_000L, R0400, 2);
        long principal = 10_000_000L; // K4: 원금 = 수량(액면 100%)
        long bookAmount = 9_990_000L;
        assertEquals(200_000L, coupon);
        assertEquals(10_200_000L, coupon + principal);
        assertEquals(10_000L, principal - bookAmount);
    }

    @Test
    @DisplayName("G-CF-03 할인채 만기: 이표 0원(빈도 0·금리 0), 원금 5,000,000원, 장부 4,950,000이면 상환손익 50,000원")
    void zeroCouponMaturity() {
        assertEquals(0L, CouponAmount.of(5_000_000L, BigDecimal.ZERO, 0));
        assertEquals(50_000L, 5_000_000L - 4_950_000L);
    }

    @Test
    @DisplayName("이표 입력 검증: 수량 0 이하, 금리 음수·null, 빈도 0/1/2/4 외, 빈도 0인데 금리 ≠ 0이면 IllegalArgumentException")
    void couponRejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> CouponAmount.of(0L, R0300, 2));
        assertThrows(IllegalArgumentException.class, () -> CouponAmount.of(-10_000L, R0300, 2));
        assertThrows(IllegalArgumentException.class, () -> CouponAmount.of(10_000L, new BigDecimal("-0.01"), 2));
        assertThrows(IllegalArgumentException.class, () -> CouponAmount.of(10_000L, null, 2));
        assertThrows(IllegalArgumentException.class, () -> CouponAmount.of(10_000L, R0300, 3));
        assertThrows(IllegalArgumentException.class, () -> CouponAmount.of(10_000L, R0300, 0));
    }

    // ---------------- G-HI ----------------

    @Test
    @DisplayName("G-HI-01 이자기간 안에서 매수·매도: max(2025-12-10, 2026-01-05) = 2026-01-05 → 2026-02-10까지 36일, 5,000,000 × 0.03 × 36 / 365 = 14,794.5 → 14,794원")
    void withinPeriod() {
        assertEquals(14_794L, HoldingInterest.of(5_000_000L, R0300,
                LocalDate.of(2025, 12, 10), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 10)));
    }

    @Test
    @DisplayName("G-HI-02 이자지급일을 넘긴 보유: 취득 2025-11-01이지만 이자기간 시작 2025-12-10부터 → 2026-01-05까지 26일, 10,684원")
    void heldAcrossCouponDate() {
        assertEquals(10_684L, HoldingInterest.of(5_000_000L, R0300,
                LocalDate.of(2025, 12, 10), LocalDate.of(2025, 11, 1), LocalDate.of(2026, 1, 5)));
    }

    @Test
    @DisplayName("G-HI-03 S-CF-01 CF-5: 이자기간 시작 2025-07-06, 취득 2026-01-02, 결제 2026-01-05 → 3일, 5,000,000 × 0.03 × 3 / 365 = 1,232원")
    void flowSale() {
        assertEquals(1_232L, HoldingInterest.of(5_000_000L, R0300,
                LocalDate.of(2025, 7, 6), LocalDate.of(2026, 1, 2), LocalDate.of(2026, 1, 5)));
    }

    @Test
    @DisplayName("G-HI 경계: 결제일이 이자기간 시작일과 같으면 0원(이표일 당일 결제 매도)")
    void settlementOnPeriodStartIsZero() {
        assertEquals(0L, HoldingInterest.of(5_000_000L, R0300,
                LocalDate.of(2026, 1, 6), LocalDate.of(2026, 1, 2), LocalDate.of(2026, 1, 6)));
    }

    @Test
    @DisplayName("G-HI 경계: 결제일이 취득일과 같으면 0원, 취득일과 이자기간 시작일이 같아도 같은 날부터 센다")
    void settlementOnAcquiredDateIsZero() {
        assertEquals(0L, HoldingInterest.of(5_000_000L, R0300,
                LocalDate.of(2025, 12, 10), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 5)));
        // 시작일 = 취득일 = 2025-12-10, 26일 → G-HI-02와 같은 값
        assertEquals(10_684L, HoldingInterest.of(5_000_000L, R0300,
                LocalDate.of(2025, 12, 10), LocalDate.of(2025, 12, 10), LocalDate.of(2026, 1, 5)));
    }

    @Test
    @DisplayName("G-HI 경계: 1일 보유 10,000 × 0.03 × 1 / 365 = 0.82 → 0원, 할인채(금리 0) 매도는 0원")
    void tinyAndZeroCoupon() {
        assertEquals(0L, HoldingInterest.of(10_000L, R0300,
                LocalDate.of(2025, 12, 10), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 6)));
        assertEquals(0L, HoldingInterest.of(5_000_000L, BigDecimal.ZERO,
                LocalDate.of(2025, 1, 6), LocalDate.of(2026, 1, 2), LocalDate.of(2026, 1, 5)));
    }

    @Test
    @DisplayName("보유기간 이자 입력 검증: 수량 0 이하, 금리 음수, 날짜 null, 결제일이 시작일·취득일보다 앞이면 IllegalArgumentException")
    void holdingInterestRejectsInvalidInput() {
        LocalDate start = LocalDate.of(2025, 12, 10);
        LocalDate acquired = LocalDate.of(2026, 1, 5);
        LocalDate settle = LocalDate.of(2026, 2, 10);
        assertThrows(IllegalArgumentException.class, () -> HoldingInterest.of(0L, R0300, start, acquired, settle));
        assertThrows(IllegalArgumentException.class,
                () -> HoldingInterest.of(10_000L, new BigDecimal("-0.01"), start, acquired, settle));
        assertThrows(IllegalArgumentException.class, () -> HoldingInterest.of(10_000L, R0300, null, acquired, settle));
        assertThrows(IllegalArgumentException.class, () -> HoldingInterest.of(10_000L, R0300, start, null, settle));
        assertThrows(IllegalArgumentException.class, () -> HoldingInterest.of(10_000L, R0300, start, acquired, null));
        assertThrows(IllegalArgumentException.class,
                () -> HoldingInterest.of(10_000L, R0300, start, acquired, LocalDate.of(2026, 1, 4)));
        assertThrows(IllegalArgumentException.class,
                () -> HoldingInterest.of(10_000L, R0300, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 1, 1), settle));
    }
}
