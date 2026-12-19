package dev.bondflow.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** 경과이자. 핵심판은 ACT_ACT_ICMA(정기 이자기간)만. docs/conventions/day-count.md. */
public final class AccruedInterest {

    private AccruedInterest() {
    }

    /**
     * 경과이자 = floor(수량 × (금리 / 연 지급횟수) × (결제일 − 시작일) / (종료일 − 시작일)).
     * 할인채(couponFrequency 0)는 0을 돌려준다.
     *
     * @param quantity        액면금액(원), 0보다 큼
     * @param couponRate      표면금리, 비율(3.5% = 0.035), 0 이상
     * @param couponFrequency 연 지급횟수 1, 2, 4 (할인채 0)
     * @param periodStart     이자기간 시작일(휴일 미조정)
     * @param periodEnd       이자기간 종료일(휴일 미조정), periodStart보다 뒤
     * @param settlementDate  결제일, periodStart ≤ settlementDate < periodEnd
     * @throws IllegalArgumentException 위 조건을 어기면
     */
    public static long actActIcma(long quantity, BigDecimal couponRate, int couponFrequency,
                                  LocalDate periodStart, LocalDate periodEnd, LocalDate settlementDate) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive: " + quantity);
        }
        if (couponRate == null || couponRate.signum() < 0) {
            throw new IllegalArgumentException("couponRate must be zero or positive: " + couponRate);
        }
        if (couponFrequency != 0 && couponFrequency != 1 && couponFrequency != 2 && couponFrequency != 4) {
            throw new IllegalArgumentException("couponFrequency must be 0, 1, 2 or 4: " + couponFrequency);
        }
        if (couponFrequency == 0 && couponRate.signum() != 0) {
            throw new IllegalArgumentException("zero-coupon bond must have couponRate 0: " + couponRate);
        }
        if (periodStart == null || periodEnd == null || settlementDate == null || !periodStart.isBefore(periodEnd)) {
            throw new IllegalArgumentException("invalid period: " + periodStart + " ~ " + periodEnd);
        }
        if (settlementDate.isBefore(periodStart) || !settlementDate.isBefore(periodEnd)) {
            throw new IllegalArgumentException(
                    "settlementDate must be in [periodStart, periodEnd): " + settlementDate);
        }
        if (couponFrequency == 0) {
            return 0;
        }
        long accruedDays = ChronoUnit.DAYS.between(periodStart, settlementDate);
        long periodDays = ChronoUnit.DAYS.between(periodStart, periodEnd);
        // 곱셈을 모두 끝낸 뒤 나눗셈은 한 번만 하고, 마지막에 한 번 절사한다.
        BigDecimal numerator = BigDecimal.valueOf(quantity)
                .multiply(couponRate)
                .multiply(BigDecimal.valueOf(accruedDays));
        BigDecimal denominator = BigDecimal.valueOf((long) couponFrequency * periodDays);
        return Amounts.floorDivide(numerator, denominator);
    }
}
