package dev.bondflow.domain;

/**
 * 매도 결과.
 *
 * @param remaining     매도 후 보유 상태
 * @param bookReduction 장부 감소분(원)
 * @param realizedPnl   매매손익(원) = 매도 단가환산금액 − 장부 감소분. 손실이면 음수
 */
public record SaleResult(Holding remaining, long bookReduction, long realizedPnl) {
}
