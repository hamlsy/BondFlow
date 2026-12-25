package dev.bondflow.seed;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 적재 전 검증. 어긋나면 이표나 상환이 조용히 빠지거나(지급일이 비영업일) 마감이 실패하는(기간 공백) 데이터를 막는다.
 */
public final class SeedValidator {

    private SeedValidator() {
    }

    /** 문제 설명 목록. 정상이면 비어 있다. */
    public static List<String> validate(SeedData data, SeedCalendar calendar) {
        List<String> problems = new ArrayList<>();
        for (SeedBond bond : data.bonds()) {
            validateSchedule(bond, data.days().get(0), calendar, problems);
        }
        for (SeedTrade t : data.trades()) {
            SeedBond bond = data.bonds().get(t.bondNo() - 1);
            if (!calendar.isBusinessDay(t.tradeDate()) || !calendar.isBusinessDay(t.settlementDate())) {
                problems.add(t.ref() + ": trade or settlement date is not a business day");
            }
            if (t.quantity() <= 0 || t.quantity() % bond.faceUnit() != 0) {
                problems.add(t.ref() + ": quantity is not a positive multiple of the face unit");
            }
            if (!t.settlementDate().isBefore(bond.maturityDate())) {
                problems.add(t.ref() + ": settles on or after maturity");
            }
            if (bond.coupons().stream().noneMatch(c -> !t.settlementDate().isBefore(c.periodStart())
                    && t.settlementDate().isBefore(c.periodEnd()))) {
                problems.add(t.ref() + ": no coupon period contains the settlement date");
            }
        }
        return problems;
    }

    private static void validateSchedule(SeedBond bond, LocalDate firstDay, SeedCalendar calendar,
                                         List<String> problems) {
        List<SeedCoupon> coupons = bond.coupons();
        if (coupons.isEmpty()) {
            problems.add(bond.code() + ": no coupon schedule");
            return;
        }
        if (coupons.get(0).periodStart().isAfter(firstDay)) {
            problems.add(bond.code() + ": first period starts after the first business day");
        }
        for (int i = 0; i < coupons.size(); i++) {
            SeedCoupon c = coupons.get(i);
            if (!c.periodStart().isBefore(c.periodEnd())) {
                problems.add(bond.code() + " seq " + c.seq() + ": empty period");
            }
            if (!c.paymentDate().equals(calendar.nextOrSame(c.periodEnd()))) {
                problems.add(bond.code() + " seq " + c.seq() + ": payment date is not the adjusted period end");
            }
            if (c.rate().compareTo(bond.couponRate()) != 0) {
                problems.add(bond.code() + " seq " + c.seq() + ": rate differs from the bond");
            }
            if (i > 0) {
                SeedCoupon before = coupons.get(i - 1);
                if (c.periodStart().isBefore(before.periodEnd())) {
                    problems.add(bond.code() + " seq " + c.seq() + ": overlaps the previous period");
                } else if (c.periodStart().isAfter(before.periodEnd())) {
                    problems.add(bond.code() + " seq " + c.seq() + ": gap after the previous period");
                }
                if (c.seq() != before.seq() + 1) {
                    problems.add(bond.code() + " seq " + c.seq() + ": sequence is not consecutive");
                }
            }
        }
        SeedCoupon last = coupons.get(coupons.size() - 1);
        if (coupons.stream().filter(SeedCoupon::isFinal).count() != 1 || !last.isFinal()) {
            problems.add(bond.code() + ": exactly the last period must be final");
        }
        if (!last.periodEnd().equals(bond.maturityDate())) {
            problems.add(bond.code() + ": last period does not end at maturity");
        }
    }
}
