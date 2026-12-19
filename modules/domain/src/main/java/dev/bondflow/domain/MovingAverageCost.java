package dev.bondflow.domain;

import java.math.BigDecimal;

/** 이동평균 원가와 매매손익. docs/conventions/day-count.md "이동평균 원가와 매매손익". */
public final class MovingAverageCost {

    private MovingAverageCost() {
    }

    /**
     * 매수: 수량과 장부금액(매수 단가환산금액)을 더한다.
     *
     * @throws IllegalArgumentException quantity ≤ 0 또는 cleanAmount &lt; 0
     */
    public static Holding buy(Holding holding, long quantity, long cleanAmount) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("buy quantity must be positive: " + quantity);
        }
        if (cleanAmount < 0) {
            throw new IllegalArgumentException("cleanAmount must not be negative: " + cleanAmount);
        }
        return new Holding(Math.addExact(holding.quantity(), quantity),
                Math.addExact(holding.bookAmount(), cleanAmount));
    }

    /**
     * 매도: 장부 감소분 = floor(장부금액 × 매도수량 / 보유수량), 전량 매도면 장부금액 전액.
     *
     * @throws IllegalArgumentException quantity ≤ 0, quantity &gt; 보유수량, cleanAmount &lt; 0
     */
    public static SaleResult sell(Holding holding, long quantity, long cleanAmount) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("sell quantity must be positive: " + quantity);
        }
        if (quantity > holding.quantity()) {
            throw new IllegalArgumentException(
                    "sell quantity " + quantity + " exceeds holding " + holding.quantity());
        }
        if (cleanAmount < 0) {
            throw new IllegalArgumentException("cleanAmount must not be negative: " + cleanAmount);
        }
        long bookReduction;
        if (quantity == holding.quantity()) {
            bookReduction = holding.bookAmount();
        } else {
            BigDecimal numerator = BigDecimal.valueOf(holding.bookAmount()).multiply(BigDecimal.valueOf(quantity));
            bookReduction = Amounts.floorDivide(numerator, BigDecimal.valueOf(holding.quantity()));
        }
        Holding remaining = new Holding(holding.quantity() - quantity, holding.bookAmount() - bookReduction);
        return new SaleResult(remaining, bookReduction, Math.subtractExact(cleanAmount, bookReduction));
    }
}
