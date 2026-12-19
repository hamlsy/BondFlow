package dev.bondflow.domain;

import java.math.BigDecimal;

/**
 * 금액 공통 규칙: 중간 계산은 BigDecimal, 저장 직전 원 미만 절사.
 * 산식은 분자를 정확히 곱한 뒤 {@link #floorDivide}로 한 번만 나누고 절사한다.
 * 정밀도를 제한한 곱셈·나눗셈은 반올림으로 1원이 올라갈 수 있어 쓰지 않는다.
 */
public final class Amounts {

    private Amounts() {
    }

    /** 원 미만을 절사해 원 단위 정수로 만든다(RoundingMode.DOWN). */
    public static long truncate(BigDecimal value) {
        throw new UnsupportedOperationException("구현 전");
    }

}
