package dev.bondflow.seed;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 합성 데이터 생성(H9, L절). 실제 종목이나 거래를 쓰지 않는다.
 * 알고리즘이 명세로 고정된 {@link Random}과 StrictMath만 써서 같은 설정이면 어디서나 같은 데이터가 나온다.
 */
public final class SeedGenerator {

    static final int DAYS = 20;
    static final LocalDate FIRST_DAY = LocalDate.of(2026, 1, 2);
    static final LocalDate PEAK_DAY = LocalDate.of(2026, 1, 15);
    static final LocalDate LAST_MATURITY = LocalDate.of(2027, 12, 28);
    static final long FACE_UNIT = 10_000;

    private static final double ZIPF_S = 1.1;
    private static final double SELL_RATIO = 0.4;
    private static final double T0_RATIO = 0.5;
    private static final int MIN_LOTS = 100;      // 100만 원
    private static final int MAX_LOTS = 10_000;   // 1억 원
    private static final int MIN_PRICE = 9_000;
    private static final int MAX_PRICE = 11_000;
    private static final int SELL_ATTEMPTS = 500;

    private SeedGenerator() {
    }

    public static SeedData generate(SeedConfig config, SeedCalendar calendar) {
        Random random = new Random(config.seed());
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = calendar.nextOrSame(FIRST_DAY); days.size() < DAYS; d = calendar.next(d)) {
            days.add(d);
        }
        List<SeedBond> bonds = bonds(config, days, calendar, random);
        List<SeedTrade> trades = trades(config, days, bonds, calendar, random);
        return new SeedData(config, List.copyOf(days), List.copyOf(bonds), List.copyOf(trades));
    }

    static int[] shuffledNumbers(int n, Random random) {
        int[] numbers = new int[n];
        for (int i = 0; i < n; i++) {
            numbers[i] = i + 1;
        }
        for (int i = n - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int swap = numbers[i];
            numbers[i] = numbers[j];
            numbers[j] = swap;
        }
        return numbers;
    }

    private static List<SeedBond> bonds(SeedConfig config, List<LocalDate> days, SeedCalendar calendar,
                                        Random random) {
        int n = config.bonds();
        int zeros = n / 5;        // 할인채 20%
        int maturing = n / 20;    // 기간 안 만기 5%
        int[] typeOrder = shuffledNumbers(n, random);
        int[] maturityOrder = shuffledNumbers(n, random);
        LocalDate lastDay = days.get(days.size() - 1);
        // 만기 상환을 볼 잔고가 쌓이도록 다섯째 영업일부터 만기를 둔다
        LocalDate firstMaturity = days.get(4);
        LocalDate afterPeriod = lastDay.plusMonths(1).withDayOfMonth(1);

        List<SeedBond> bonds = new ArrayList<>(n);
        for (int no = 1; no <= n; no++) {
            boolean zero = typeOrder[no - 1] <= zeros;
            LocalDate maturity;
            do {
                maturity = maturityOrder[no - 1] <= maturing
                        ? between(firstMaturity, lastDay, random)
                        : between(afterPeriod, LAST_MATURITY, random);
                // 29일 이후는 월을 거슬러 갈 때 날짜가 밀려 정기 이자기간이 깨진다
            } while (maturity.getDayOfMonth() > 28 || calendar.nextOrSame(maturity).isAfter(lastDay)
                    && !maturity.isAfter(lastDay));
            bonds.add(zero ? zeroBond(no, maturity, calendar, random) : fixedBond(no, maturity, calendar, random));
        }
        return bonds;
    }

    private static SeedBond zeroBond(int no, LocalDate maturity, SeedCalendar calendar, Random random) {
        int years = 1 + random.nextInt(3);
        while (!maturity.minusYears(years).isBefore(FIRST_DAY)) {
            years++;
        }
        LocalDate issue = maturity.minusYears(years);
        SeedCoupon only = new SeedCoupon(1, issue, maturity, calendar.nextOrSame(maturity), BigDecimal.ZERO, true);
        return new SeedBond(no, code(no), "합성 할인채 " + no, "ZERO", issue, maturity, BigDecimal.ZERO, 0, FACE_UNIT,
                List.of(only));
    }

    private static SeedBond fixedBond(int no, LocalDate maturity, SeedCalendar calendar, Random random) {
        int periods = 1;
        while (!maturity.minusMonths(6L * periods).isBefore(FIRST_DAY)) {
            periods++;
        }
        periods += random.nextInt(5);
        LocalDate issue = maturity.minusMonths(6L * periods);
        BigDecimal rate = BigDecimal.valueOf(20 + random.nextInt(31), 3); // 2.0% ~ 5.0%, 0.1%p 간격
        List<SeedCoupon> coupons = new ArrayList<>();
        for (int seq = 1; seq <= periods; seq++) {
            LocalDate start = maturity.minusMonths(6L * (periods - seq + 1));
            LocalDate end = maturity.minusMonths(6L * (periods - seq));
            if (end.isAfter(FIRST_DAY)) {
                coupons.add(new SeedCoupon(seq, start, end, calendar.nextOrSame(end), rate, seq == periods));
            }
        }
        return new SeedBond(no, code(no), "합성 고정금리채 " + no, "FIXED", issue, maturity, rate, 2, FACE_UNIT,
                coupons);
    }

    private static String code(int no) {
        return "SB-%05d".formatted(no);
    }

    private static LocalDate between(LocalDate from, LocalDate to, Random random) {
        return from.plusDays(random.nextInt((int) ChronoUnit.DAYS.between(from, to) + 1));
    }

    private static List<SeedTrade> trades(SeedConfig config, List<LocalDate> days, List<SeedBond> bonds,
                                          SeedCalendar calendar, Random random) {
        Zipf portfolioPick = new Zipf(config.portfolios(), ZIPF_S, random);
        Zipf bondPick = new Zipf(config.bonds(), ZIPF_S, random);
        int keys = config.portfolios() * config.bonds();
        // 전날까지 결제된 수량(로트)에서 이미 판 수량을 뺀 값. 이 안에서만 팔면 반영 순서와 상관없이 음수가 없다.
        long[] sellable = new long[keys];
        long[] boughtT1Yesterday = new long[keys];
        List<SeedTrade> trades = new ArrayList<>(config.trades());

        for (int dayIndex = 0; dayIndex < days.size(); dayIndex++) {
            LocalDate day = days.get(dayIndex);
            LocalDate nextDay = calendar.next(day);
            long[] settlesToday = boughtT1Yesterday;
            long[] boughtT1 = new long[keys];
            int count = tradesOn(dayIndex, days, config.trades());
            for (int i = 0; i < count; i++) {
                boolean t0 = random.nextDouble() < T0_RATIO;
                LocalDate settlement = t0 ? day : nextDay;
                boolean sell = dayIndex > 0 && random.nextDouble() < SELL_RATIO;
                int portfolio = 0;
                int bond = 0;
                int key = -1;
                if (sell) {
                    sell = false;
                    for (int attempt = 0; attempt < SELL_ATTEMPTS && !sell; attempt++) {
                        portfolio = portfolioPick.next(random);
                        bond = bondPick.next(random);
                        key = (portfolio - 1) * config.bonds() + bond - 1;
                        sell = sellable[key] >= MIN_LOTS && tradable(bonds.get(bond - 1), settlement);
                    }
                }
                if (!sell) {
                    do {
                        portfolio = portfolioPick.next(random);
                        bond = bondPick.next(random);
                    } while (!tradable(bonds.get(bond - 1), settlement));
                    key = (portfolio - 1) * config.bonds() + bond - 1;
                }
                long lots;
                if (sell) {
                    // 한 번에 다 팔지 않고 남은 수량의 1/4까지만 판다. 몰리는 날에도 매도할 잔고가 남는다.
                    long max = Math.max(MIN_LOTS, Math.min(MAX_LOTS, sellable[key] / 4));
                    lots = MIN_LOTS + random.nextInt((int) (max - MIN_LOTS) + 1);
                    sellable[key] -= lots;
                } else {
                    lots = MIN_LOTS + random.nextInt(MAX_LOTS - MIN_LOTS + 1);
                    (t0 ? settlesToday : boughtT1)[key] += lots;
                }
                trades.add(new SeedTrade("SEED-%09d".formatted(trades.size() + 1), portfolio, bond,
                        sell ? "SELL" : "BUY", day, t0 ? "T0" : "T1", settlement, lots * FACE_UNIT,
                        BigDecimal.valueOf(MIN_PRICE + random.nextInt(MAX_PRICE - MIN_PRICE + 1))));
            }
            // 오늘 결제된 매수(어제 T1, 오늘 T0)는 내일부터 팔 수 있다
            for (int k = 0; k < keys; k++) {
                sellable[k] += settlesToday[k];
            }
            boughtT1Yesterday = boughtT1;
        }
        return trades;
    }

    private static boolean tradable(SeedBond bond, LocalDate settlement) {
        return settlement.isBefore(bond.maturityDate());
    }

    /** 몰리는 날에 30%, 나머지는 19일에 고르게. 나누어떨어지지 않는 몫은 앞날부터 1건씩 더한다. */
    private static int tradesOn(int dayIndex, List<LocalDate> days, int total) {
        int peakIndex = days.indexOf(PEAK_DAY);
        int peak = (int) (total * 3L / 10);
        if (dayIndex == peakIndex) {
            return peak;
        }
        int others = days.size() - 1;
        int order = dayIndex < peakIndex ? dayIndex : dayIndex - 1;
        return (total - peak) / others + (order < (total - peak) % others ? 1 : 0);
    }
}
