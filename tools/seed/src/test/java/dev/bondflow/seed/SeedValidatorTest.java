package dev.bondflow.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * SeedValidator가 망가진 일정을 잡는지(L절 "생성기는 적재 전에 데이터를 검증한다").
 * 정상 생성 데이터에서 고정금리채 하나의 record 한 군데만 바꾼다.
 */
@DisplayName("합성 데이터 검증 L")
class SeedValidatorTest {

    static SeedCalendar calendar;
    static SeedData valid;
    /** 회차가 3개 이상인 첫 고정금리채의 bonds 목록 위치. */
    static int target;

    @BeforeAll
    static void generate() {
        calendar = SeedCalendar.load();
        valid = SeedGenerator.generate(new SeedConfig(42, 1_000, 10, 100), calendar);
        for (int i = 0; i < valid.bonds().size(); i++) {
            SeedBond b = valid.bonds().get(i);
            if ("FIXED".equals(b.type()) && b.coupons().size() >= 3) {
                target = i;
                return;
            }
        }
        throw new IllegalStateException("회차 3개 이상인 고정금리채가 없다");
    }

    private static SeedBond bond() {
        return valid.bonds().get(target);
    }

    private static SeedData withBond(SeedBond changed) {
        List<SeedBond> bonds = new ArrayList<>(valid.bonds());
        bonds.set(target, changed);
        return new SeedData(valid.config(), valid.days(), bonds, valid.trades());
    }

    private static SeedData withCoupon(int index, UnaryOperator<SeedCoupon> change) {
        SeedBond b = bond();
        List<SeedCoupon> coupons = new ArrayList<>(b.coupons());
        coupons.set(index, change.apply(coupons.get(index)));
        return withBond(new SeedBond(b.no(), b.code(), b.name(), b.type(), b.issueDate(), b.maturityDate(),
                b.couponRate(), b.couponFrequency(), b.faceUnit(), coupons));
    }

    private static SeedCoupon coupon(SeedCoupon c, LocalDate start, LocalDate end, LocalDate payment, BigDecimal rate,
                                     boolean isFinal) {
        return new SeedCoupon(c.seq(), start, end, payment, rate, isFinal);
    }

    private static void assertRejected(SeedData broken, String what) {
        List<String> problems = SeedValidator.validate(broken, calendar);
        // 바꾸기 전 데이터는 문제 0건이므로, 비어 있지 않으면 바꾼 한 곳을 잡은 것이다
        assertFalse(problems.isEmpty(), what + "을(를) 잡아야 한다 (채권 " + bond().code() + ")");
    }

    @Test
    @DisplayName("기준: 바꾸지 않은 생성 데이터는 문제 0건")
    void validDataPasses() {
        assertEquals(List.of(), SeedValidator.validate(valid, calendar));
    }

    @Test
    @DisplayName("지급일이 휴일이면 잡는다 (첫 회차 지급일을 그 뒤 첫 비영업일로)")
    void paymentOnHoliday() {
        SeedCoupon first = bond().coupons().get(0);
        LocalDate holiday = first.paymentDate().plusDays(1);
        while (calendar.isBusinessDay(holiday)) {
            holiday = holiday.plusDays(1);
        }
        LocalDate h = holiday;
        assertRejected(withCoupon(0, c -> coupon(c, c.periodStart(), c.periodEnd(), h, c.rate(), c.isFinal())),
                "휴일 지급일");
    }

    @Test
    @DisplayName("이자기간이 겹치면 잡는다 (둘째 회차 시작을 하루 앞당김)")
    void overlappingPeriods() {
        assertRejected(withCoupon(1, c -> coupon(c, c.periodStart().minusDays(1), c.periodEnd(), c.paymentDate(),
                c.rate(), c.isFinal())), "기간 겹침");
    }

    @Test
    @DisplayName("이자기간 사이가 비면 잡는다 (둘째 회차 시작을 하루 늦춤)")
    void gapBetweenPeriods() {
        assertRejected(withCoupon(1, c -> coupon(c, c.periodStart().plusDays(1), c.periodEnd(), c.paymentDate(),
                c.rate(), c.isFinal())), "기간 공백");
    }

    @Test
    @DisplayName("마지막 회차가 0개면 잡는다 (isFinal을 false로)")
    void noFinalCoupon() {
        int last = bond().coupons().size() - 1;
        assertTrue(bond().coupons().get(last).isFinal());
        assertRejected(withCoupon(last, c -> coupon(c, c.periodStart(), c.periodEnd(), c.paymentDate(), c.rate(),
                false)), "isFinal 0개");
    }

    @Test
    @DisplayName("마지막 회차가 2개면 잡는다 (첫 회차 isFinal을 true로)")
    void twoFinalCoupons() {
        assertRejected(withCoupon(0, c -> coupon(c, c.periodStart(), c.periodEnd(), c.paymentDate(), c.rate(),
                true)), "isFinal 2개");
    }

    @Test
    @DisplayName("마지막 기간 종료일이 만기일과 다르면 잡는다 (채권 만기일만 하루 늦춤)")
    void finalPeriodEndDiffersFromMaturity() {
        SeedBond b = bond();
        assertRejected(withBond(new SeedBond(b.no(), b.code(), b.name(), b.type(), b.issueDate(),
                b.maturityDate().plusDays(1), b.couponRate(), b.couponFrequency(), b.faceUnit(), b.coupons())),
                "마지막 기간 종료 ≠ 만기");
    }

    @Test
    @DisplayName("일정 금리가 채권 금리와 다르면 잡는다 (둘째 회차 금리 + 0.001)")
    void couponRateMismatch() {
        assertRejected(withCoupon(1, c -> coupon(c, c.periodStart(), c.periodEnd(), c.paymentDate(),
                c.rate().add(new BigDecimal("0.001")), c.isFinal())), "금리 불일치");
    }
}
