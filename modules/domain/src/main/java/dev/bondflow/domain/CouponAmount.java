package dev.bondflow.domain;

import java.math.BigDecimal;

/** 정기 이표 금액. ACT_ACT_ICMA에서는 이자기간 일수와 무관하게 일정하다. docs/conventions/day-count.md. */
public final class CouponAmount {

    private CouponAmount() {
    }

    /**
     * 이표 금액 = floor(수량 × 금리 / 연 지급횟수). 할인채(couponFrequency 0)는 0.
     *
     * @param quantity        기준 수량(액면금액, 원), 0보다 큼
     * @param couponRate      연 표면금리, 비율, 0 이상
     * @param couponFrequency 연 지급횟수 1, 2, 4 (할인채 0)
     * @throws IllegalArgumentException 위 조건을 어기면
     */
    public static long of(long quantity, BigDecimal couponRate, int couponFrequency) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive: " + quantity);
        }
        if (couponRate == null || couponRate.signum() < 0) {
            throw new IllegalArgumentException("couponRate must be zero or positive: " + couponRate);
        }
        if (couponFrequency != 0 && couponFrequency != 1 && couponFrequency != 2 && couponFrequency != 4) {
            throw new IllegalArgumentException("couponFrequency must be 0, 1, 2 or 4: " + couponFrequency);
        }
        if (couponFrequency == 0) {
            if (couponRate.signum() != 0) {
                throw new IllegalArgumentException("zero-coupon bond must have couponRate 0: " + couponRate);
            }
            return 0;
        }
        return Amounts.floorDivide(BigDecimal.valueOf(quantity).multiply(couponRate),
                BigDecimal.valueOf(couponFrequency));
    }
}
