package dev.bondflow.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 합성 데이터 생성기(10만 건, seed 42). DB 없이 돈다.
 *
 * <p>근거: H9(포트폴리오 100, 채권 2,000, 업무일 20, Zipf s=1.1, 몰린 날 30%, seed 42, T0/T1 50%),
 * L1~L6(기간, 몰리는 날 2026-01-15, 고정 80%·할인 20%, 기간 안 만기 5%, 첫날 매수만·매도 40%, 값 범위),
 * K2(결제일 < 만기일), K7(이표채 결제일이 속한 이자기간 존재), I1(수량은 face_unit 배수), B6·H8(지급일은 영업일).
 * 스키마: trade_ref VARCHAR2(40), clean_price NUMBER(12,3).
 */
@DisplayName("합성 데이터 생성기 H9·L (10만 건)")
class SeedGeneratorTest {

    static final int TRADES = 100_000;
    static final LocalDate FIRST = LocalDate.of(2026, 1, 2);
    static final LocalDate LAST = LocalDate.of(2026, 1, 29);
    static final LocalDate HOT_DAY = LocalDate.of(2026, 1, 15);
    static final LocalDate MATURITY_LIMIT = LocalDate.of(2027, 12, 31);

    static SeedCalendar calendar;
    static SeedData data;

    @BeforeAll
    static void generate() {
        calendar = SeedCalendar.load();
        data = SeedGenerator.generate(SeedConfig.of(TRADES), calendar);
    }

    private static Map<Integer, SeedBond> bondsByNo() {
        return data.bonds().stream().collect(Collectors.toMap(SeedBond::no, b -> b));
    }

    // ---------------- 재현성·건수 ----------------

    @Test
    @DisplayName("SeedConfig.of(100,000) = seed 42, 포트폴리오 100, 채권 2,000")
    void defaultConfig() {
        assertEquals(new SeedConfig(42, TRADES, 100, 2000), SeedConfig.of(TRADES));
        assertEquals(SeedConfig.of(TRADES), data.config());
    }

    @Test
    @DisplayName("H9 재현성: 같은 seed면 digest가 같고, seed만 바꾸면 digest가 다르다")
    void sameSeedSameDigest() {
        SeedData again = SeedGenerator.generate(SeedConfig.of(TRADES), calendar);
        assertEquals(data.digest(), again.digest());
        assertTrue(data.digest().matches("[0-9a-f]{64}"), "SHA-256 hex: " + data.digest());
        SeedData other = SeedGenerator.generate(new SeedConfig(43, TRADES, 100, 2000), calendar);
        assertNotEquals(data.digest(), other.digest());
    }

    @Test
    @DisplayName("정확한 건수: 거래 100,000, 채권 2,000(번호 1..2,000), 포트폴리오 번호 1..100")
    void exactCounts() {
        assertEquals(TRADES, data.trades().size());
        assertEquals(2000, data.bonds().size());
        assertEquals(Set.copyOf(rangeClosed(1, 2000)), data.bonds().stream().map(SeedBond::no).collect(Collectors.toSet()));
        assertTrue(data.trades().stream().allMatch(t -> t.portfolioNo() >= 1 && t.portfolioNo() <= 100));
        assertTrue(data.trades().stream().allMatch(t -> t.bondNo() >= 1 && t.bondNo() <= 2000));
    }

    // ---------------- 기간·몰리는 날 ----------------

    @Test
    @DisplayName("L1·L2: 업무일은 2026-01-02 ~ 2026-01-29 영업일 20개, 2026-01-15에 정확히 30%(30,000건), 나머지 19일은 고르게(차이 1건 이하)")
    void daysAndHotDay() {
        assertEquals(20, data.days().size());
        assertEquals(FIRST, data.days().get(0));
        assertEquals(LAST, data.days().get(19));
        assertEquals(HOT_DAY, data.days().get(9));
        assertTrue(data.days().stream().allMatch(calendar::isBusinessDay));
        assertEquals(data.days().stream().sorted().distinct().toList(), data.days());

        Map<LocalDate, Long> perDay = data.trades().stream()
                .collect(Collectors.groupingBy(SeedTrade::tradeDate, Collectors.counting()));
        assertEquals(Set.copyOf(data.days()), perDay.keySet());
        assertEquals(30_000L, perDay.get(HOT_DAY));
        List<Long> others = data.days().stream().filter(d -> !d.equals(HOT_DAY)).map(perDay::get).toList();
        long min = others.stream().mapToLong(Long::longValue).min().orElseThrow();
        long max = others.stream().mapToLong(Long::longValue).max().orElseThrow();
        assertTrue(max - min <= 1, "나머지 19일 건수 범위 " + min + " ~ " + max);
        assertEquals(70_000L, others.stream().mapToLong(Long::longValue).sum());
    }

    // ---------------- 채권 ----------------

    @Test
    @DisplayName("L3: 고정금리 1,600종목(반기, 금리 > 0), 할인채 400종목(빈도 0, 금리 0, 일정 1행 isFinal), face_unit 10,000")
    void bondTypes() {
        List<SeedBond> fixed = data.bonds().stream().filter(b -> "FIXED".equals(b.type())).toList();
        List<SeedBond> zero = data.bonds().stream().filter(b -> "ZERO".equals(b.type())).toList();
        assertEquals(1600, fixed.size());
        assertEquals(400, zero.size());
        for (SeedBond b : fixed) {
            assertEquals(2, b.couponFrequency(), b.code());
            assertTrue(b.couponRate().signum() > 0, b.code());
        }
        for (SeedBond b : zero) {
            assertEquals(0, b.couponFrequency(), b.code());
            assertEquals(0, b.couponRate().signum(), b.code());
            assertEquals(1, b.coupons().size(), b.code());
            SeedCoupon only = b.coupons().get(0);
            assertEquals(b.issueDate(), only.periodStart(), b.code());
            assertEquals(b.maturityDate(), only.periodEnd(), b.code());
            assertEquals(0, only.rate().signum(), b.code());
            assertTrue(only.isFinal(), b.code());
        }
        assertTrue(data.bonds().stream().allMatch(b -> b.faceUnit() == 10_000L));
        assertEquals(2000, data.bonds().stream().map(SeedBond::code).distinct().count(), "채권 코드 유일");
    }

    @Test
    @DisplayName("L4: 기간 안(2026-01-02 ~ 01-29) 만기 정확히 100종목이고 상환 지급일도 기간 안 영업일. 나머지는 2026-01-29 뒤 ~ 2027-12-31")
    void maturities() {
        List<SeedBond> inPeriod = data.bonds().stream()
                .filter(b -> !b.maturityDate().isBefore(FIRST) && !b.maturityDate().isAfter(LAST)).toList();
        assertEquals(100, inPeriod.size());
        for (SeedBond b : inPeriod) {
            SeedCoupon last = finalCoupon(b);
            assertTrue(data.days().contains(last.paymentDate()), b.code() + " 상환 지급일 " + last.paymentDate());
        }
        for (SeedBond b : data.bonds()) {
            if (!inPeriod.contains(b)) {
                assertTrue(b.maturityDate().isAfter(LAST) && !b.maturityDate().isAfter(MATURITY_LIMIT),
                        b.code() + " 만기 " + b.maturityDate());
            }
        }
    }

    @Test
    @DisplayName("일정: 모든 회차는 2026-01-02 이후에 끝나고, 지급일은 영업일이며, 생성 데이터는 SeedValidator를 통과한다")
    void schedulesAreValid() {
        for (SeedBond b : data.bonds()) {
            assertTrue(!b.coupons().isEmpty(), b.code());
            for (SeedCoupon c : b.coupons()) {
                assertTrue(c.periodEnd().isAfter(FIRST), b.code() + " seq " + c.seq());
                assertTrue(calendar.isBusinessDay(c.paymentDate()), b.code() + " 지급일 " + c.paymentDate());
                assertTrue(c.seq() >= 1, b.code());
            }
            assertEquals(1, b.coupons().stream().filter(SeedCoupon::isFinal).count(), b.code());
        }
        assertEquals(List.of(), SeedValidator.validate(data, calendar));
    }

    // ---------------- 거래 ----------------

    @Test
    @DisplayName("L5: 첫날 2026-01-02는 매수만, 이후 매도 비율은 40% ± 2%p")
    void sideRatio() {
        assertEquals(0, data.trades().stream()
                .filter(t -> t.tradeDate().equals(FIRST) && "SELL".equals(t.side())).count());
        List<SeedTrade> later = data.trades().stream().filter(t -> t.tradeDate().isAfter(FIRST)).toList();
        double sellRatio = later.stream().filter(t -> "SELL".equals(t.side())).count() / (double) later.size();
        assertTrue(Math.abs(sellRatio - 0.40) <= 0.02, "매도 비율 " + sellRatio);
        assertTrue(data.trades().stream().allMatch(t -> "BUY".equals(t.side()) || "SELL".equals(t.side())));
    }

    @Test
    @DisplayName("H9: T0/T1 각각 50% ± 1%p, T0 결제일 = 체결일, T1 결제일 = 다음 영업일")
    void settlementCycle() {
        long t0 = data.trades().stream().filter(t -> "T0".equals(t.cycle())).count();
        long t1 = data.trades().stream().filter(t -> "T1".equals(t.cycle())).count();
        assertEquals(TRADES, t0 + t1);
        assertTrue(Math.abs(t0 / (double) TRADES - 0.5) <= 0.01, "T0 비율 " + t0 / (double) TRADES);
        for (SeedTrade t : data.trades()) {
            LocalDate expected = "T0".equals(t.cycle()) ? t.tradeDate() : calendar.next(t.tradeDate());
            assertEquals(expected, t.settlementDate(), t.ref());
        }
    }

    @Test
    @DisplayName("L6·I1: 수량 1,000,000 ~ 100,000,000이고 face_unit 배수, 단가 9,000 ~ 11,000이고 소수 3자리 이하")
    void valueRanges() {
        Map<Integer, SeedBond> bonds = bondsByNo();
        BigDecimal min = new BigDecimal("9000");
        BigDecimal max = new BigDecimal("11000");
        for (SeedTrade t : data.trades()) {
            assertTrue(t.quantity() >= 1_000_000L && t.quantity() <= 100_000_000L, t.ref() + " 수량 " + t.quantity());
            assertEquals(0, t.quantity() % bonds.get(t.bondNo()).faceUnit(), t.ref());
            assertTrue(t.cleanPrice().compareTo(min) >= 0 && t.cleanPrice().compareTo(max) <= 0,
                    t.ref() + " 단가 " + t.cleanPrice());
            assertTrue(t.cleanPrice().stripTrailingZeros().scale() <= 3, t.ref() + " 단가 " + t.cleanPrice());
        }
    }

    @Test
    @DisplayName("K2·K7: 결제일 < 만기일, 이표채는 결제일이 속한 이자기간(period_start ≤ 결제일 < period_end)이 있다")
    void settlementInsideCouponPeriod() {
        Map<Integer, SeedBond> bonds = bondsByNo();
        for (SeedTrade t : data.trades()) {
            SeedBond b = bonds.get(t.bondNo());
            assertTrue(t.tradeDate().isBefore(b.maturityDate()), t.ref());
            assertTrue(t.settlementDate().isBefore(b.maturityDate()), t.ref() + " 결제 " + t.settlementDate()
                    + " 만기 " + b.maturityDate());
            if ("FIXED".equals(b.type())) {
                long periods = b.coupons().stream()
                        .filter(c -> !c.periodStart().isAfter(t.settlementDate()) && t.settlementDate().isBefore(c.periodEnd()))
                        .count();
                assertEquals(1, periods, t.ref() + " 결제일 " + t.settlementDate() + "이 속한 기간 수");
            }
        }
    }

    @Test
    @DisplayName("ref: 모두 유일, 40자 이하, 길이가 같아 문자열 정렬 = 생성 순서이고 그 순서에서 체결일이 줄지 않는다")
    void refsUniqueAndSortable() {
        Set<String> refs = new HashSet<>();
        for (SeedTrade t : data.trades()) {
            assertTrue(refs.add(t.ref()), "중복 ref " + t.ref());
            assertTrue(t.ref().length() <= 40, t.ref());
        }
        assertEquals(1, data.trades().stream().map(t -> t.ref().length()).distinct().count(), "ref 길이 고정");
        List<SeedTrade> byRef = new ArrayList<>(data.trades());
        byRef.sort(Comparator.comparing(SeedTrade::ref));
        for (int i = 1; i < byRef.size(); i++) {
            assertTrue(!byRef.get(i).tradeDate().isBefore(byRef.get(i - 1).tradeDate()),
                    byRef.get(i - 1).ref() + " → " + byRef.get(i).ref());
        }
    }

    // ---------------- 편중 ----------------

    /**
     * Zipf(s = 1.1, N = 100): H = Σ k^-1.1 (k = 1..100), 1위 점유율 = 1 / H = 0.2338, 상위 10 = 0.6265.
     * 매도가 보유 안에서만 만들어지고 모자라면 매수로 바뀌므로(L5) 허용오차를 3%p로 둔다.
     */
    @Test
    @DisplayName("H9 Zipf 포트폴리오: 1위 점유율 23.4% ± 3%p, 상위 10 점유율 62.6% ± 3%p")
    void portfolioZipf() {
        List<Long> counts = sortedCounts(data.trades().stream()
                .collect(Collectors.groupingBy(SeedTrade::portfolioNo, Collectors.counting())));
        double top1 = counts.get(0) / (double) TRADES;
        double top10 = counts.stream().limit(10).mapToLong(Long::longValue).sum() / (double) TRADES;
        assertTrue(Math.abs(top1 - zipfShare(100, 1)) <= 0.03, "1위 점유율 " + top1);
        assertTrue(Math.abs(top10 - zipfShare(100, 10)) <= 0.03, "상위 10 점유율 " + top10);
    }

    /** Zipf(s = 1.1, N = 2,000): 1위 이론 점유율 16.9%, 1위 대 1,001~2,000위 평균의 이론 비는 약 2,900배. */
    @Test
    @DisplayName("H9 Zipf 채권: 1위 채권 건수가 하위 절반 평균의 50배 이상이고 1위 점유율 5% 이상")
    void bondZipf() {
        Map<Integer, Long> byBond = data.trades().stream()
                .collect(Collectors.groupingBy(SeedTrade::bondNo, Collectors.counting()));
        List<Long> counts = new ArrayList<>();
        for (int no = 1; no <= 2000; no++) {
            counts.add(byBond.getOrDefault(no, 0L));
        }
        counts.sort(Comparator.reverseOrder());
        double bottomHalfAvg = counts.subList(1000, 2000).stream().mapToLong(Long::longValue).average().orElse(0);
        assertTrue(counts.get(0) >= 50 * bottomHalfAvg, "1위 " + counts.get(0) + ", 하위 절반 평균 " + bottomHalfAvg);
        assertTrue(counts.get(0) / (double) TRADES >= 0.05, "1위 점유율 " + counts.get(0) / (double) TRADES);
        assertTrue(zipfShare(2000, 1) > 0.16 && zipfShare(2000, 1) < 0.18);
    }

    // ---------------- 가용 수량 ----------------

    @Test
    @DisplayName("L5·I2: 앱 순서(portfolio, bond, trade_date, ref)로 굴린 독립 모의에서 매도는 전날 결제 잔고 안이고, 체결·결제 잔고가 만기 상환을 포함해 한 번도 음수가 아니다")
    void balancesNeverNegative() {
        List<String> violations = IndependentBalanceSimulation.run(data);
        assertEquals(List.of(), violations.stream().limit(20).toList(), "위반 " + violations.size() + "건");
    }

    // ---------------- 도우미 ----------------

    static double zipfShare(int n, int top) {
        double h = 0;
        for (int k = 1; k <= n; k++) {
            h += Math.pow(k, -1.1);
        }
        double s = 0;
        for (int k = 1; k <= top; k++) {
            s += Math.pow(k, -1.1);
        }
        return s / h;
    }

    private static List<Long> sortedCounts(Map<Integer, Long> counts) {
        List<Long> list = new ArrayList<>(counts.values());
        list.sort(Comparator.reverseOrder());
        return list;
    }

    private static List<Integer> rangeClosed(int from, int to) {
        List<Integer> list = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            list.add(i);
        }
        return list;
    }

    static SeedCoupon finalCoupon(SeedBond b) {
        return b.coupons().stream().filter(SeedCoupon::isFinal).findFirst().orElseThrow();
    }
}
