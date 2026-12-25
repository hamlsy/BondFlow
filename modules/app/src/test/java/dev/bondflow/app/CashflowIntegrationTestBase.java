package dev.bondflow.app;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;

import dev.bondflow.app.ExpectedStateHash.Row;

/**
 * 3주차 현금흐름(이표·만기 상환) 통합 테스트 공용 픽스처. 손계산: docs/conventions/golden-cases.md "S-CF".
 *
 * <p>테스트 캘린더(2026년 1월) 안에 이표일·만기일이 오는 합성 채권을 더 넣는다. 모두 face_unit 10,000.
 * <ul>
 *   <li>C: 고정 3.0% 반기. 회차 1 = 2025-07-06 ~ 2026-01-06, 지급 2026-01-06(화). 만기 2026-07-06.</li>
 *   <li>F: 고정 4.0% 반기. 마지막 회차 4 = 2025-07-04 ~ 2026-01-04(일), 지급 2026-01-05(월, 휴일 다음 영업일, K1).</li>
 *   <li>F2: 고정 5.0% 반기. 마지막 회차 2 = 2025-07-04 ~ 2026-01-04, 지급 2026-01-05. 격리 테스트용.</li>
 *   <li>Z: 할인채. 회차 1 = 2025-01-06 ~ 2026-01-06, 지급 2026-01-06, is_final Y(B5).</li>
 * </ul>
 */
abstract class CashflowIntegrationTestBase extends CloseIntegrationTestBase {

    static final long BOND_C = 9_300_011L;
    static final long BOND_F = 9_300_012L;
    static final long BOND_Z = 9_300_013L;
    static final long BOND_F2 = 9_300_014L;

    @BeforeEach
    void insertCashflowBonds() {
        insertBond(BOND_C, "TB-C", "합성 고정금리채 C", "FIXED", "2025-07-06", "2026-07-06", "0.030", 2);
        insertSchedule(BOND_C, 1, "2025-07-06", "2026-01-06", "2026-01-06", "0.030", "N");
        insertSchedule(BOND_C, 2, "2026-01-06", "2026-07-06", "2026-07-06", "0.030", "Y");

        insertBond(BOND_F, "TB-F", "합성 고정금리채 F(만기 일요일)", "FIXED", "2024-01-04", "2026-01-04", "0.040", 2);
        insertSchedule(BOND_F, 3, "2025-01-04", "2025-07-04", "2025-07-04", "0.040", "N");
        insertSchedule(BOND_F, 4, "2025-07-04", "2026-01-04", "2026-01-05", "0.040", "Y");

        insertBond(BOND_F2, "TB-F2", "합성 고정금리채 F2(만기 일요일)", "FIXED", "2025-01-04", "2026-01-04", "0.050", 2);
        insertSchedule(BOND_F2, 1, "2025-01-04", "2025-07-04", "2025-07-04", "0.050", "N");
        insertSchedule(BOND_F2, 2, "2025-07-04", "2026-01-04", "2026-01-05", "0.050", "Y");

        insertBond(BOND_Z, "TB-Z", "합성 할인채 Z", "ZERO", "2025-01-06", "2026-01-06", "0", 0);
        insertSchedule(BOND_Z, 1, "2025-01-06", "2026-01-06", "2026-01-06", "0", "Y");
    }

    protected void insertBond(long id, String code, String name, String type, String issue, String maturity,
                            String rate, int frequency) {
        jdbc.update("""
                INSERT INTO bond_instrument (bond_id, bond_code, bond_name, bond_type, issue_date, maturity_date,
                                             coupon_rate, coupon_frequency, face_unit, day_count_convention, status)
                VALUES (?, ?, ?, ?, TO_DATE(?, 'YYYY-MM-DD'), TO_DATE(?, 'YYYY-MM-DD'), TO_NUMBER(?), ?, ?,
                        'ACT_ACT_ICMA', 'ACTIVE')
                """, id, code, name, type, issue, maturity, rate, frequency, FACE_UNIT);
    }

    protected void insertSchedule(long bondId, int seq, String start, String end, String payment, String rate,
                                String isFinal) {
        jdbc.update("""
                INSERT INTO bond_coupon_schedule (bond_id, coupon_seq, period_start, period_end, payment_date,
                                                  coupon_rate, is_final)
                VALUES (?, ?, TO_DATE(?, 'YYYY-MM-DD'), TO_DATE(?, 'YYYY-MM-DD'), TO_DATE(?, 'YYYY-MM-DD'),
                        TO_NUMBER(?), ?)
                """, bondId, seq, start, end, payment, rate, isFinal);
    }

    /** 입력 마감 → 체결 마감 → 결제 마감(둘 다 COMPLETED 기대). */
    protected void closeBothBases(String date) throws Exception {
        closeExecutionDay(date);
        runCloseExpectCompleted(date, SETTLEMENT);
    }

    /**
     * ACTIVE 현금흐름 반영 행. 형식:
     * portfolio|bond|seq|event|basis|payment_date|base_quantity|coupon|principal|quantity_delta|book_delta|realized_pnl
     */
    protected List<String> activeCashflows() {
        return jdbc.query("""
                SELECT portfolio_id, bond_id, coupon_seq, event_type, basis, TO_CHAR(payment_date, 'YYYY-MM-DD'),
                       base_quantity, coupon_amount, principal_amount, quantity_delta, book_amount_delta, realized_pnl
                  FROM cashflow_posting
                 WHERE posting_status = 'ACTIVE'
                 ORDER BY portfolio_id, bond_id, coupon_seq, event_type, basis
                """, (rs, i) -> rs.getLong(1) + "|" + rs.getLong(2) + "|" + rs.getInt(3) + "|" + rs.getString(4) + "|"
                + rs.getString(5) + "|" + rs.getString(6) + "|" + rs.getLong(7) + "|" + rs.getLong(8) + "|"
                + rs.getLong(9) + "|" + rs.getLong(10) + "|" + rs.getLong(11) + "|" + rs.getString(12));
    }

    /** 스냅샷 경과이자(J5). 형식: portfolio|bond|quantity|accrued_interest, 결정적 정렬. */
    protected List<String> snapshotAccrued(String date, String basis) {
        return jdbc.query("""
                SELECT portfolio_id, bond_id, quantity, accrued_interest FROM position_day_snapshot
                 WHERE biz_date = TO_DATE(?, 'YYYY-MM-DD') AND basis = ?
                 ORDER BY portfolio_id, bond_id
                """, (rs, i) -> rs.getLong(1) + "|" + rs.getLong(2) + "|" + rs.getLong(3) + "|" + rs.getLong(4),
                date, basis);
    }

    static String accrued(long portfolio, long bond, long quantity, long accrued) {
        return portfolio + "|" + bond + "|" + quantity + "|" + accrued;
    }

    static String coupon(long portfolio, long bond, int seq, String payment, long base, long amount) {
        return portfolio + "|" + bond + "|" + seq + "|COUPON|SETTLEMENT|" + payment + "|" + base + "|" + amount
                + "|0|0|0|null";
    }

    static String redemption(long portfolio, long bond, int seq, String basis, String payment, long quantity,
                             long book) {
        return portfolio + "|" + bond + "|" + seq + "|REDEMPTION|" + basis + "|" + payment + "|" + quantity + "|0|"
                + quantity + "|" + (-quantity) + "|" + (-book) + "|" + (quantity - book);
    }

    static Row zero(long portfolio, long bond, String basis) {
        return Row.of(portfolio, bond, basis, 0L, 0L, null);
    }
}
