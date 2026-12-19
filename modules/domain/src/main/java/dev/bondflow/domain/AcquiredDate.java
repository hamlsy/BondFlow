package dev.bondflow.domain;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 가중평균 취득일(J4). 기준일은 체결 기준이면 체결일, 결제 기준이면 결제일이다.
 */
public final class AcquiredDate {

    private AcquiredDate() {
    }

    /**
     * 매수 뒤 가중평균 취득일.
     *
     * @param current     매수 전 취득일. 매수 전 수량이 0이면 무시한다
     * @param currentQty  매수 전 수량(0 이상)
     * @param basisDate   이 매수의 기준일
     * @param buyQty      매수 수량(1 이상)
     * @return 수량 0에서 매수하면 basisDate, 아니면 current + floor(일수 × buyQty / (currentQty + buyQty))
     */
    public static LocalDate afterBuy(LocalDate current, long currentQty, LocalDate basisDate, long buyQty) {
        if (currentQty < 0) {
            throw new IllegalArgumentException("currentQty must be zero or positive: " + currentQty);
        }
        if (buyQty <= 0) {
            throw new IllegalArgumentException("buyQty must be positive: " + buyQty);
        }
        if (basisDate == null) {
            throw new IllegalArgumentException("basisDate is required");
        }
        if (currentQty == 0) {
            return basisDate;
        }
        if (current == null) {
            throw new IllegalArgumentException("current date is required when currentQty > 0");
        }
        long days = ChronoUnit.DAYS.between(current, basisDate);
        BigInteger shift = BigInteger.valueOf(days).multiply(BigInteger.valueOf(buyQty));
        BigInteger total = BigInteger.valueOf(currentQty).add(BigInteger.valueOf(buyQty));
        // floor: 음수 일수(과거 기준일)도 내림
        BigInteger[] qr = shift.divideAndRemainder(total);
        BigInteger floor = qr[1].signum() < 0 ? qr[0].subtract(BigInteger.ONE) : qr[0];
        return current.plusDays(floor.longValueExact());
    }

    /** 매도 뒤 취득일. 남은 수량이 0이면 null, 아니면 그대로. */
    public static LocalDate afterSell(LocalDate current, long remainingQty) {
        if (remainingQty < 0) {
            throw new IllegalArgumentException("remainingQty must be zero or positive: " + remainingQty);
        }
        return remainingQty == 0 ? null : current;
    }
}
