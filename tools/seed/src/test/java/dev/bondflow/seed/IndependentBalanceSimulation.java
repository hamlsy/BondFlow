package dev.bondflow.seed;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 생성기 구현을 쓰지 않고 앱의 마감 순서를 따로 굴려 보는 잔고 모의(L5, I2, K1·K4).
 *
 * <p>업무일마다 다음 순서로 굴린다.
 * <ol>
 *   <li>매도 가용(L5): 전날까지 결제된 잔고 − 아직 결제되지 않은 이전 매도 − 그날 앞선 매도 − 이번 매도 ≥ 0</li>
 *   <li>체결 기준: 그날 체결된 거래를 결정적 정렬 (portfolio, bond, trade_date, ref)로 반영, 매번 ≥ 0</li>
 *   <li>체결 기준 만기 상환: 마지막 회차 지급일 = 그날이면 수량 0</li>
 *   <li>결제 기준: 결제일 = 그날인 거래를 같은 정렬로 반영, 매번 ≥ 0</li>
 *   <li>결제 기준 만기 상환</li>
 * </ol>
 * 위반은 설명 문자열로 모은다.
 */
final class IndependentBalanceSimulation {

    static final Comparator<SeedTrade> CLOSE_ORDER = Comparator
            .comparingInt(SeedTrade::portfolioNo)
            .thenComparingInt(SeedTrade::bondNo)
            .thenComparing(SeedTrade::tradeDate)
            .thenComparing(SeedTrade::ref);

    private IndependentBalanceSimulation() {
    }

    private static long key(int portfolioNo, int bondNo) {
        return ((long) portfolioNo << 32) | bondNo;
    }

    static List<String> run(SeedData data) {
        List<String> violations = new ArrayList<>();
        Map<Integer, LocalDate> redemptionDay = new HashMap<>();
        for (SeedBond b : data.bonds()) {
            for (SeedCoupon c : b.coupons()) {
                if (c.isFinal()) {
                    redemptionDay.put(b.no(), c.paymentDate());
                }
            }
        }
        List<SeedTrade> sorted = new ArrayList<>(data.trades());
        sorted.sort(CLOSE_ORDER);

        Map<Long, Long> execution = new HashMap<>();
        Map<Long, Long> settlement = new HashMap<>();
        // 체결됐지만 아직 결제되지 않은 매도 수량
        Map<Long, Long> pendingSells = new HashMap<>();

        for (LocalDate day : data.days()) {
            // 1) L5 매도 가용: 전날 결제 잔고 기준
            Map<Long, Long> usedToday = new HashMap<>(pendingSells);
            for (SeedTrade t : sorted) {
                if (!t.tradeDate().equals(day) || !"SELL".equals(t.side())) {
                    continue;
                }
                long k = key(t.portfolioNo(), t.bondNo());
                long used = usedToday.merge(k, t.quantity(), Long::sum);
                long settledPrev = settlement.getOrDefault(k, 0L);
                if (used > settledPrev) {
                    violations.add("L5 " + t.ref() + " " + day + ": 매도 누계 " + used + " > 전날 결제 잔고 " + settledPrev);
                }
            }
            // 2) 체결 기준
            for (SeedTrade t : sorted) {
                if (!t.tradeDate().equals(day)) {
                    continue;
                }
                long k = key(t.portfolioNo(), t.bondNo());
                long q = execution.merge(k, "BUY".equals(t.side()) ? t.quantity() : -t.quantity(), Long::sum);
                if (q < 0) {
                    violations.add("EXECUTION " + t.ref() + " " + day + ": 잔고 " + q);
                }
                if ("SELL".equals(t.side())) {
                    pendingSells.merge(k, t.quantity(), Long::sum);
                }
            }
            redeem(execution, redemptionDay, day);
            // 4) 결제 기준
            for (SeedTrade t : sorted) {
                if (!t.settlementDate().equals(day)) {
                    continue;
                }
                long k = key(t.portfolioNo(), t.bondNo());
                long q = settlement.merge(k, "BUY".equals(t.side()) ? t.quantity() : -t.quantity(), Long::sum);
                if (q < 0) {
                    violations.add("SETTLEMENT " + t.ref() + " " + day + ": 잔고 " + q);
                }
                if ("SELL".equals(t.side())) {
                    pendingSells.merge(k, -t.quantity(), Long::sum);
                }
            }
            redeem(settlement, redemptionDay, day);
        }
        return violations;
    }

    private static void redeem(Map<Long, Long> balances, Map<Integer, LocalDate> redemptionDay, LocalDate day) {
        balances.replaceAll((k, q) -> day.equals(redemptionDay.get((int) (k & 0xffffffffL))) ? 0L : q);
    }
}
