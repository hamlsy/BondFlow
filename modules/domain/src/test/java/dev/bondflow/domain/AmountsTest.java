package dev.bondflow.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 금액 공통 규칙(B1): 원 미만 절사. docs/conventions/day-count.md "공통". */
class AmountsTest {

    @Test
    @DisplayName("원 미만은 반올림하지 않고 절사한다: 1,214,814.789 → 1,214,814")
    void truncatesFraction() {
        assertEquals(1_214_814L, Amounts.truncate(new BigDecimal("1214814.789")));
    }

    @Test
    @DisplayName("소수부가 0이면 값이 그대로다: 30,703,500.000 → 30,703,500")
    void keepsWholeWon() {
        assertEquals(30_703_500L, Amounts.truncate(new BigDecimal("30703500.000")));
    }
}
