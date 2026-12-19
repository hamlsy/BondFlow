package dev.bondflow.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 단가 → 단가환산금액 골든 케이스. 기대값과 손계산: docs/conventions/golden-cases.md "G-PX".
 * 명세 E절 골든 케이스 G-PX-01~03 (1주차). DB 없이 돈다.
 */
class PriceConversionGoldenTest {

    private static final long FACE_UNIT = 10_000L;

    @Test
    @DisplayName("G-PX-01 액면가 단가 10000.000이면 단가환산금액은 수량과 같다")
    void parPrice() {
        assertEquals(50_000_000L,
                PriceConversion.cleanAmount(50_000_000L, new BigDecimal("10000.000"), FACE_UNIT));
    }

    @Test
    @DisplayName("G-PX-02 할증 단가 10234.500은 3,000단위 × 단가로 30,703,500원이 된다")
    void premiumPrice() {
        assertEquals(30_703_500L,
                PriceConversion.cleanAmount(30_000_000L, new BigDecimal("10234.500"), FACE_UNIT));
    }

    @Test
    @DisplayName("G-PX-03 단가 9876.543 × 123단위 = 1,214,814.789원은 원 미만을 절사해 1,214,814원이 된다")
    void truncatesBelowOneWon() {
        assertEquals(1_214_814L,
                PriceConversion.cleanAmount(1_230_000L, new BigDecimal("9876.543"), FACE_UNIT));
    }

    @Test
    @DisplayName("G-ERR-04 수량이 face_unit의 배수가 아니면 IllegalArgumentException")
    void rejectsQuantityNotMultipleOfFaceUnit() {
        assertThrows(IllegalArgumentException.class,
                () -> PriceConversion.cleanAmount(1_235_000L, new BigDecimal("10000.000"), FACE_UNIT));
    }

    @Test
    @DisplayName("수량이 0이면 IllegalArgumentException (수량은 0보다 커야 한다)")
    void rejectsZeroQuantity() {
        assertThrows(IllegalArgumentException.class,
                () -> PriceConversion.cleanAmount(0L, new BigDecimal("10000.000"), FACE_UNIT));
    }
}
