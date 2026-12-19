package dev.bondflow.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 이동평균 원가와 매매손익 골든 케이스. 기대값과 손계산: docs/conventions/golden-cases.md "G-PNL".
 * 명세 E절 골든 케이스 G-PNL-01~03 (1주차) + 추가 G-PNL-04. DB 없이 돈다.
 * 단가환산금액 입력은 G-PX 산식으로 손계산한 값이다(이 테스트는 PriceConversion에 의존하지 않는다).
 */
class MovingAverageCostGoldenTest {

    @Test
    @DisplayName("G-PNL-01 단일 매수 후 전량 매도: 장부금액 전액 감소, 매매손익 80,000원, 보유 0")
    void singleBuyThenSellAll() {
        Holding afterBuy = MovingAverageCost.buy(Holding.empty(), 10_000_000L, 10_150_000L);
        assertEquals(new Holding(10_000_000L, 10_150_000L), afterBuy);

        SaleResult sale = MovingAverageCost.sell(afterBuy, 10_000_000L, 10_230_000L);
        assertEquals(10_150_000L, sale.bookReduction());
        assertEquals(80_000L, sale.realizedPnl());
        assertEquals(Holding.empty(), sale.remaining());
    }

    @Test
    @DisplayName("G-PNL-02 2회 매수 후 일부 매도: 장부 감소분 7,063,922.04 → 7,063,922원 절사, 매매손익 6,078원")
    void twoBuysThenPartialSell() {
        Holding h = MovingAverageCost.buy(Holding.empty(), 30_000_000L, 30_703_500L);
        h = MovingAverageCost.buy(h, 20_000_000L, 19_753_086L);
        assertEquals(new Holding(50_000_000L, 50_456_586L), h);

        SaleResult sale = MovingAverageCost.sell(h, 7_000_000L, 7_070_000L);
        assertEquals(7_063_922L, sale.bookReduction());
        assertEquals(6_078L, sale.realizedPnl());
        assertEquals(new Holding(43_000_000L, 43_392_664L), sale.remaining());
    }

    @Test
    @DisplayName("G-PNL-03 손실 매도: 장부 감소분 5,117,250원, 매매손익은 음수 -129,600원")
    void lossOnSale() {
        Holding h = MovingAverageCost.buy(Holding.empty(), 20_000_000L, 20_469_000L);

        SaleResult sale = MovingAverageCost.sell(h, 5_000_000L, 4_987_650L);
        assertEquals(5_117_250L, sale.bookReduction());
        assertEquals(-129_600L, sale.realizedPnl());
        assertEquals(new Holding(15_000_000L, 15_351_750L), sale.remaining());
    }

    @Test
    @DisplayName("G-PNL-04 일부 매도 후 나머지 전량 매도: 남은 장부 43,392,664원 전액 감소, 장부금액 정확히 0")
    void partialThenRemainingSellLeavesZeroBook() {
        Holding h = MovingAverageCost.buy(Holding.empty(), 30_000_000L, 30_703_500L);
        h = MovingAverageCost.buy(h, 20_000_000L, 19_753_086L);
        SaleResult first = MovingAverageCost.sell(h, 7_000_000L, 7_070_000L);

        SaleResult last = MovingAverageCost.sell(first.remaining(), 43_000_000L, 43_215_000L);
        assertEquals(43_392_664L, last.bookReduction());
        assertEquals(-177_664L, last.realizedPnl());
        assertEquals(Holding.empty(), last.remaining());
        // 장부 감소분 합 = 총 매수 장부금액 (절사로 버린 원 미만이 누락되지 않는다)
        assertEquals(50_456_586L, first.bookReduction() + last.bookReduction());
    }

    @Test
    @DisplayName("G-ERR-03 보유수량을 초과해 매도하면 IllegalArgumentException")
    void rejectsSellOverHolding() {
        Holding h = new Holding(10_000_000L, 10_150_000L);
        assertThrows(IllegalArgumentException.class,
                () -> MovingAverageCost.sell(h, 10_010_000L, 10_000_000L));
    }

    @Test
    @DisplayName("매수 수량이 0 이하이면 IllegalArgumentException")
    void rejectsNonPositiveBuyQuantity() {
        assertThrows(IllegalArgumentException.class,
                () -> MovingAverageCost.buy(Holding.empty(), 0L, 0L));
    }
}
