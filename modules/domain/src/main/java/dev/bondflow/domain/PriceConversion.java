package dev.bondflow.domain;

import java.math.BigDecimal;

/** 단가 → 금액 환산. docs/conventions/day-count.md "단가 → 금액". */
public final class PriceConversion {

    private PriceConversion() {
    }

    /**
     * 단가환산금액 = floor(수량 × 단가 / face_unit).
     *
     * @param quantity   액면금액(원), 0보다 크고 faceUnit의 배수
     * @param cleanPrice faceUnit 기준 clean price, 0보다 큼
     * @param faceUnit   단가 기준 액면 단위(예: 10,000), 0보다 큼
     * @throws IllegalArgumentException 위 조건을 어기면
     */
    public static long cleanAmount(long quantity, BigDecimal cleanPrice, long faceUnit) {
        if (faceUnit <= 0) {
            throw new IllegalArgumentException("faceUnit must be positive: " + faceUnit);
        }
        if (quantity <= 0 || quantity % faceUnit != 0) {
            throw new IllegalArgumentException("quantity must be a positive multiple of faceUnit: " + quantity);
        }
        if (cleanPrice == null || cleanPrice.signum() <= 0) {
            throw new IllegalArgumentException("cleanPrice must be positive: " + cleanPrice);
        }
        BigDecimal numerator = BigDecimal.valueOf(quantity).multiply(cleanPrice);
        return Amounts.floorDivide(numerator, BigDecimal.valueOf(faceUnit));
    }
}
