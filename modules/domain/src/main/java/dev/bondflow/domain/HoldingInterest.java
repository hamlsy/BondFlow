package dev.bondflow.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** 매도분의 보유기간 이자(B4, K3). BondFlow 프로젝트 규칙이며 일수는 실제 일수 / 365다. */
public final class HoldingInterest {

    private static final BigDecimal YEAR_DAYS = BigDecimal.valueOf(365);

    private HoldingInterest() {
    }

    /**
     * 보유기간 이자 = floor(매도수량 × 표면금리 × (매도 결제일 − max(이자기간 시작일, 가중평균 취득일)) / 365).
     *
     * @param quantity       매도수량(액면금액, 원), 0보다 큼
     * @param couponRate     연 표면금리, 비율, 0 이상(할인채 0)
     * @param periodStart    매도 결제일이 속한 이자기간의 시작일(휴일 미조정)
     * @param acquiredDate   매도 직전 결제 기준 가중평균 취득일
     * @param settlementDate 매도 결제일, periodStart와 acquiredDate보다 앞이 아님
     * @throws IllegalArgumentException 위 조건을 어기면
     */
    public static long of(long quantity, BigDecimal couponRate, LocalDate periodStart, LocalDate acquiredDate,
                          LocalDate settlementDate) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive: " + quantity);
        }
        if (couponRate == null || couponRate.signum() < 0) {
            throw new IllegalArgumentException("couponRate must be zero or positive: " + couponRate);
        }
        if (periodStart == null || acquiredDate == null || settlementDate == null
                || settlementDate.isBefore(periodStart) || settlementDate.isBefore(acquiredDate)) {
            throw new IllegalArgumentException("settlementDate " + settlementDate + " must not be before periodStart "
                    + periodStart + " or acquiredDate " + acquiredDate);
        }
        LocalDate from = periodStart.isAfter(acquiredDate) ? periodStart : acquiredDate;
        long days = ChronoUnit.DAYS.between(from, settlementDate);
        return Amounts.floorDivide(
                BigDecimal.valueOf(quantity).multiply(couponRate).multiply(BigDecimal.valueOf(days)), YEAR_DAYS);
    }
}
