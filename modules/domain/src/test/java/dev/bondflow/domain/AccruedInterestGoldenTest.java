package dev.bondflow.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 경과이자 ACT_ACT_ICMA 골든 케이스. 기대값과 손계산: docs/conventions/golden-cases.md "G-AI".
 * 명세 E절 골든 케이스 G-AI-01~03 (1주차) + 추가 G-AI-04~06. DB 없이 돈다.
 */
class AccruedInterestGoldenTest {

    // G-AI-01~03 공통 채권: 반기 지급, 이자기간 184일
    private static final long QTY = 100_000_000L;
    private static final BigDecimal RATE = new BigDecimal("0.035");
    private static final int SEMI_ANNUAL = 2;
    private static final LocalDate START = LocalDate.of(2026, 3, 15);
    private static final LocalDate END = LocalDate.of(2026, 9, 15);

    @Test
    @DisplayName("G-AI-01 이자기간 첫날 결제하면 경과이자는 0원")
    void firstDayOfPeriodIsZero() {
        assertEquals(0L, AccruedInterest.actActIcma(QTY, RATE, SEMI_ANNUAL, START, END, START));
    }

    @Test
    @DisplayName("G-AI-02 기간 중간(78/184일) 결제: 1,750,000 × 78 / 184 = 741,847.826 → 741,847원")
    void midPeriod() {
        assertEquals(741_847L,
                AccruedInterest.actActIcma(QTY, RATE, SEMI_ANNUAL, START, END, LocalDate.of(2026, 6, 1)));
    }

    @Test
    @DisplayName("G-AI-03 이자지급일 전날(183/184일) 결제: 1,740,489.130 → 1,740,489원")
    void dayBeforeCouponDate() {
        assertEquals(1_740_489L,
                AccruedInterest.actActIcma(QTY, RATE, SEMI_ANNUAL, START, END, LocalDate.of(2026, 9, 14)));
    }

    @Test
    @DisplayName("G-AI-04 분기 지급(41/90일): 743,750 × 41 / 90 = 338,819.444 → 338,819원")
    void quarterlyMidPeriod() {
        assertEquals(338_819L, AccruedInterest.actActIcma(70_000_000L, new BigDecimal("0.0425"), 4,
                LocalDate.of(2026, 1, 10), LocalDate.of(2026, 4, 10), LocalDate.of(2026, 2, 20)));
    }

    @Test
    @DisplayName("G-AI-05 할인채(연 지급횟수 0, 금리 0)는 경과이자 0원")
    void discountBondIsZero() {
        assertEquals(0L, AccruedInterest.actActIcma(QTY, BigDecimal.ZERO, 0, START, END,
                LocalDate.of(2026, 6, 1)));
    }

    @Test
    @DisplayName("G-AI-06 연 1회 지급, 윤년 366일 기간(91/366일): 280,000 × 91 / 366 = 69,617.486 → 69,617원")
    void annualLeapYearPeriod() {
        assertEquals(69_617L, AccruedInterest.actActIcma(10_000_000L, new BigDecimal("0.028"), 1,
                LocalDate.of(2027, 12, 1), LocalDate.of(2028, 12, 1), LocalDate.of(2028, 3, 1)));
    }

    @Test
    @DisplayName("G-ERR-01 결제일이 이자기간 시작일 전이면 IllegalArgumentException")
    void rejectsSettlementBeforePeriodStart() {
        assertThrows(IllegalArgumentException.class, () -> AccruedInterest.actActIcma(
                QTY, RATE, SEMI_ANNUAL, START, END, LocalDate.of(2026, 3, 14)));
    }

    @Test
    @DisplayName("G-ERR-02 결제일이 이자기간 종료일과 같으면 다음 기간에 속하므로 IllegalArgumentException")
    void rejectsSettlementOnPeriodEnd() {
        assertThrows(IllegalArgumentException.class, () -> AccruedInterest.actActIcma(
                QTY, RATE, SEMI_ANNUAL, START, END, END));
    }

    @Test
    @DisplayName("이자기간 종료일이 시작일보다 뒤가 아니면 IllegalArgumentException")
    void rejectsEmptyPeriod() {
        assertThrows(IllegalArgumentException.class, () -> AccruedInterest.actActIcma(
                QTY, RATE, SEMI_ANNUAL, START, START, START));
    }
}
