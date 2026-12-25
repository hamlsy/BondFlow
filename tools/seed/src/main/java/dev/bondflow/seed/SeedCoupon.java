package dev.bondflow.seed;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 이자기간은 휴일 미조정, 지급일만 다음 영업일로 조정한 날짜(H8). */
public record SeedCoupon(int seq, LocalDate periodStart, LocalDate periodEnd, LocalDate paymentDate, BigDecimal rate,
                         boolean isFinal) {
}
