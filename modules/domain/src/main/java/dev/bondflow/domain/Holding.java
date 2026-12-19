package dev.bondflow.domain;

/**
 * 한 포트폴리오·채권·기준의 보유 상태(이동평균 원가).
 *
 * @param quantity   보유 액면금액(원), 0 이상
 * @param bookAmount 장부금액(원, 단가환산금액 기준), 0 이상. quantity가 0이면 0
 */
public record Holding(long quantity, long bookAmount) {

    public Holding {
        if (quantity < 0 || bookAmount < 0 || (quantity == 0 && bookAmount != 0)) {
            throw new IllegalArgumentException("invalid holding: quantity=" + quantity + ", bookAmount=" + bookAmount);
        }
    }

    public static Holding empty() {
        return new Holding(0, 0);
    }
}
