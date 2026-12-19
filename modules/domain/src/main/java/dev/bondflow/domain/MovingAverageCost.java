package dev.bondflow.domain;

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
        throw new UnsupportedOperationException("구현 전");
    }

    /**
     * 매도: 장부 감소분 = floor(장부금액 × 매도수량 / 보유수량), 전량 매도면 장부금액 전액.
     *
     * @throws IllegalArgumentException quantity ≤ 0, quantity &gt; 보유수량, cleanAmount &lt; 0
     */
    public static SaleResult sell(Holding holding, long quantity, long cleanAmount) {
        throw new UnsupportedOperationException("구현 전");
    }
}
