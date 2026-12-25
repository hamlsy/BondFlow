package dev.bondflow.seed;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** no는 1부터 시작하는 생성기 안의 번호다. DB ID는 적재할 때 시퀀스로 받는다. */
public record SeedBond(int no, String code, String name, String type, LocalDate issueDate, LocalDate maturityDate,
                       BigDecimal couponRate, int couponFrequency, long faceUnit, List<SeedCoupon> coupons) {

    public SeedBond {
        coupons = List.copyOf(coupons);
    }
}
