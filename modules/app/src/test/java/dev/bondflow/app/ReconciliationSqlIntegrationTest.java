package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 대사 SQL(tests/sql) 검증. 결과 0행 = 통과.
 *
 * <p>픽스처는 반영·잔고·합계를 손으로 맞춰 넣은 일관 상태다. 계산 과정은
 * docs/conventions/golden-cases.md "대사 SQL 픽스처 (R-FIX-01)" 절에 있다. 일관 상태에서 0행,
 * 값 하나를 어긋나게 하면 그 키 1행이 나와야 한다.
 */
@DisplayName("대사 SQL INV-01·INV-02")
class ReconciliationSqlIntegrationTest extends OracleIntegrationTestBase {

    static final String INV01 = readReconciliationSql("inv01_position_equals_postings.sql");
    static final String INV02 = readReconciliationSql("inv02_holding_summary_equals_positions.sql");

    static final long CE_EXEC = 9_500_001L;
    static final long CE_EXEC_ROLLED_BACK = 9_500_002L;
    static final long CE_SETTLE = 9_500_003L;

    static final long T1 = 9_400_001L;
    static final long T2 = 9_400_002L;
    static final long T3 = 9_400_003L;
    static final long T4 = 9_400_004L;
    static final long T5 = 9_400_005L;

    @BeforeEach
    void insertConsistentFixture() {
        // R-FIX-01 거래 (trade_date 2026-01-02)
        insertTradeRow(T1, "R-T1", PORTFOLIO_A, BOND_X, "BUY", "T0", "2026-01-02", 30_000_000L, "10050.000");
        insertTradeRow(T2, "R-T2", PORTFOLIO_A, BOND_X, "SELL", "T1", "2026-01-05", 10_000_000L, "10100.000");
        insertTradeRow(T3, "R-T3", PORTFOLIO_B, BOND_X, "BUY", "T0", "2026-01-02", 20_000_000L, "9980.000");
        insertTradeRow(T4, "R-T4", PORTFOLIO_A, BOND_Y, "BUY", "T1", "2026-01-05", 5_000_000L, "10000.000");
        insertTradeRow(T5, "R-T5", PORTFOLIO_B, BOND_Y, "BUY", "T1", "2026-01-05", 3_000_000L, "10000.000");

        insertCloseExecutionRow(CE_EXEC, "2026-01-02", "EXECUTION", "COMPLETED");
        insertCloseExecutionRow(CE_EXEC_ROLLED_BACK, "2026-01-02", "EXECUTION", "FAILED");
        insertCloseExecutionRow(CE_SETTLE, "2026-01-02", "SETTLEMENT", "COMPLETED");

        // 체결 기준 ACTIVE 반영
        insertTradePostingRow(9_600_001L, T1, "EXECUTION", "ACTIVE", null, CE_EXEC, 30_000_000L, 30_150_000L);
        insertTradePostingRow(9_600_002L, T2, "EXECUTION", "ACTIVE", null, CE_EXEC, -10_000_000L, -10_050_000L);
        insertTradePostingRow(9_600_003L, T3, "EXECUTION", "ACTIVE", null, CE_EXEC, 20_000_000L, 19_960_000L);
        insertTradePostingRow(9_600_004L, T4, "EXECUTION", "ACTIVE", null, CE_EXEC, 5_000_000L, 5_000_000L);
        insertTradePostingRow(9_600_005L, T5, "EXECUTION", "ACTIVE", null, CE_EXEC, 3_000_000L, 3_000_000L);
        // 롤백된 이전 시도. 대사에서 빠져야 한다(A2)
        insertTradePostingRow(9_600_006L, T3, "EXECUTION", "ROLLED_BACK", CE_EXEC_ROLLED_BACK, CE_EXEC_ROLLED_BACK,
                20_000_000L, 19_960_000L);
        // 결제 기준 ACTIVE 반영 (T0 거래만 2026-01-02에 결제)
        insertTradePostingRow(9_600_007L, T1, "SETTLEMENT", "ACTIVE", null, CE_SETTLE, 30_000_000L, 30_150_000L);
        insertTradePostingRow(9_600_008L, T3, "SETTLEMENT", "ACTIVE", null, CE_SETTLE, 20_000_000L, 19_960_000L);

        // 현금흐름 반영: 이표(결제 기준, 수량·장부 변동 0)와 상환(체결 기준, 수량·장부 감소)
        jdbc.update("""
                INSERT INTO cashflow_posting (cashflow_posting_id, portfolio_id, bond_id, coupon_seq, event_type, basis,
                    payment_date, base_quantity, coupon_amount, principal_amount, quantity_delta, book_amount_delta,
                    posting_status, close_execution_id)
                VALUES (9700001, ?, ?, 2, 'COUPON', 'SETTLEMENT', DATE '2026-03-16', 30000000, 525000, 0, 0, 0,
                    'ACTIVE', ?)
                """, PORTFOLIO_A, BOND_X, CE_SETTLE);
        jdbc.update("""
                INSERT INTO cashflow_posting (cashflow_posting_id, portfolio_id, bond_id, coupon_seq, event_type, basis,
                    payment_date, base_quantity, coupon_amount, principal_amount, quantity_delta, book_amount_delta,
                    posting_status, close_execution_id)
                VALUES (9700002, ?, ?, 2, 'REDEMPTION', 'EXECUTION', DATE '2026-06-10', 3000000, 0, 3000000,
                    -3000000, -3000000, 'ACTIVE', ?)
                """, PORTFOLIO_B, BOND_Y, CE_EXEC);

        // 잔고 (R-FIX-01 손계산 결과)
        insertPositionRow(PORTFOLIO_A, BOND_X, "EXECUTION", 20_000_000L, 20_100_000L);
        insertPositionRow(PORTFOLIO_A, BOND_X, "SETTLEMENT", 30_000_000L, 30_150_000L);
        insertPositionRow(PORTFOLIO_B, BOND_X, "EXECUTION", 20_000_000L, 19_960_000L);
        insertPositionRow(PORTFOLIO_B, BOND_X, "SETTLEMENT", 20_000_000L, 19_960_000L);
        insertPositionRow(PORTFOLIO_A, BOND_Y, "EXECUTION", 5_000_000L, 5_000_000L);
        insertPositionRow(PORTFOLIO_B, BOND_Y, "EXECUTION", 0L, 0L);

        // 채권별 보유 합계
        insertHoldingSummaryRow(BOND_X, "EXECUTION", 40_000_000L);
        insertHoldingSummaryRow(BOND_X, "SETTLEMENT", 50_000_000L);
        insertHoldingSummaryRow(BOND_Y, "EXECUTION", 5_000_000L);
    }

    private List<Map<String, Object>> inv01() {
        return jdbc.queryForList(INV01);
    }

    private List<Map<String, Object>> inv02() {
        return jdbc.queryForList(INV02);
    }

    private static long num(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    // INV-01, INV-02 (필수 테스트 1, ADR-003)
    @Test
    @DisplayName("INV-01·02: 반영·잔고·합계가 일관되면 두 대사 SQL 모두 0행 (롤백 행 제외, 현금흐름 포함)")
    void consistentFixturePassesBothReconciliations() {
        assertThat(inv01()).isEmpty();
        assertThat(inv02()).isEmpty();
    }

    // INV-01
    @Test
    @DisplayName("INV-01: 잔고 수량 하나가 반영 순변동과 다르면 그 (포트폴리오, 채권, 기준) 1행을 돌려준다")
    void inv01DetectsQuantityMismatch() {
        jdbc.update("UPDATE position SET quantity = quantity + 10000000 WHERE portfolio_id = ? AND bond_id = ? AND basis = 'EXECUTION'",
                PORTFOLIO_A, BOND_X);

        List<Map<String, Object>> rows = inv01();

        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.get(0);
        assertThat(num(row, "PORTFOLIO_ID")).isEqualTo(PORTFOLIO_A);
        assertThat(num(row, "BOND_ID")).isEqualTo(BOND_X);
        assertThat(row.get("BASIS")).isEqualTo("EXECUTION");
        assertThat(num(row, "POSITION_QUANTITY")).isEqualTo(30_000_000L);
        assertThat(num(row, "POSTING_QUANTITY")).isEqualTo(20_000_000L);
    }

    // INV-01
    @Test
    @DisplayName("INV-01: 장부금액이 1원만 달라도 잡는다")
    void inv01DetectsBookAmountMismatch() {
        jdbc.update("UPDATE position SET book_amount = book_amount - 1 WHERE portfolio_id = ? AND bond_id = ? AND basis = 'SETTLEMENT'",
                PORTFOLIO_B, BOND_X);

        List<Map<String, Object>> rows = inv01();

        assertThat(rows).hasSize(1);
        assertThat(num(rows.get(0), "PORTFOLIO_ID")).isEqualTo(PORTFOLIO_B);
        assertThat(rows.get(0).get("BASIS")).isEqualTo("SETTLEMENT");
        assertThat(num(rows.get(0), "POSITION_BOOK_AMOUNT")).isEqualTo(19_959_999L);
        assertThat(num(rows.get(0), "POSTING_BOOK_AMOUNT")).isEqualTo(19_960_000L);
    }

    // INV-01
    @Test
    @DisplayName("INV-01: 반영은 있는데 잔고 행이 없으면 잡는다")
    void inv01DetectsMissingPosition() {
        jdbc.update("DELETE FROM position WHERE portfolio_id = ? AND bond_id = ? AND basis = 'SETTLEMENT'",
                PORTFOLIO_B, BOND_X);

        List<Map<String, Object>> rows = inv01();

        assertThat(rows).hasSize(1);
        assertThat(num(rows.get(0), "PORTFOLIO_ID")).isEqualTo(PORTFOLIO_B);
        assertThat(num(rows.get(0), "POSITION_QUANTITY")).isZero();
        assertThat(num(rows.get(0), "POSTING_QUANTITY")).isEqualTo(20_000_000L);
    }

    // INV-01
    @Test
    @DisplayName("INV-01: 반영 없이 잔고 행만 있으면 잡는다 (시작 잔고 0)")
    void inv01DetectsPositionWithoutPostings() {
        insertPositionRow(PORTFOLIO_B, BOND_Y, "SETTLEMENT", 10_000_000L, 10_000_000L);

        List<Map<String, Object>> rows = inv01();

        assertThat(rows).hasSize(1);
        assertThat(num(rows.get(0), "PORTFOLIO_ID")).isEqualTo(PORTFOLIO_B);
        assertThat(num(rows.get(0), "BOND_ID")).isEqualTo(BOND_Y);
        assertThat(rows.get(0).get("BASIS")).isEqualTo("SETTLEMENT");
        assertThat(num(rows.get(0), "POSTING_QUANTITY")).isZero();
    }

    // INV-01
    @Test
    @DisplayName("INV-01: ROLLED_BACK 행을 ACTIVE로 되살리면 순변동이 늘어 잡힌다 (ACTIVE만 합산하는지 확인)")
    void inv01CountsOnlyActivePostings() {
        // 같은 키의 ACTIVE 행을 먼저 롤백 처리해야 유니크 인덱스를 지킨다
        jdbc.update("UPDATE trade_posting SET posting_status = 'ROLLED_BACK', rolled_back_by = ? WHERE posting_id = 9600003",
                CE_EXEC_ROLLED_BACK);
        jdbc.update("UPDATE trade_posting SET posting_status = 'ACTIVE', rolled_back_by = NULL WHERE posting_id = 9600006");
        assertThat(inv01()).isEmpty();

        jdbc.update("UPDATE trade_posting SET posting_status = 'ROLLED_BACK', rolled_back_by = ? WHERE posting_id = 9600006",
                CE_EXEC_ROLLED_BACK);

        List<Map<String, Object>> rows = inv01();

        assertThat(rows).hasSize(1);
        assertThat(num(rows.get(0), "PORTFOLIO_ID")).isEqualTo(PORTFOLIO_B);
        assertThat(num(rows.get(0), "POSTING_QUANTITY")).isZero();
        assertThat(num(rows.get(0), "POSITION_QUANTITY")).isEqualTo(20_000_000L);
    }

    // INV-01
    @Test
    @DisplayName("INV-01: 상환 현금흐름 반영을 빼면 잔고 0과 어긋나 잡힌다 (현금흐름 포함 확인)")
    void inv01IncludesCashflowPostings() {
        jdbc.update("UPDATE cashflow_posting SET posting_status = 'ROLLED_BACK', rolled_back_by = ? WHERE cashflow_posting_id = 9700002",
                CE_EXEC_ROLLED_BACK);

        List<Map<String, Object>> rows = inv01();

        assertThat(rows).hasSize(1);
        assertThat(num(rows.get(0), "PORTFOLIO_ID")).isEqualTo(PORTFOLIO_B);
        assertThat(num(rows.get(0), "BOND_ID")).isEqualTo(BOND_Y);
        assertThat(num(rows.get(0), "POSITION_QUANTITY")).isZero();
        assertThat(num(rows.get(0), "POSTING_QUANTITY")).isEqualTo(3_000_000L);
    }

    // INV-02
    @Test
    @DisplayName("INV-02: 채권별 합계 수량이 잔고 합과 다르면 그 (채권, 기준) 1행을 돌려준다")
    void inv02DetectsSummaryMismatch() {
        jdbc.update("UPDATE bond_holding_summary SET total_quantity = 49990000 WHERE bond_id = ? AND basis = 'SETTLEMENT'",
                BOND_X);

        List<Map<String, Object>> rows = inv02();

        assertThat(inv01()).isEmpty();
        assertThat(rows).hasSize(1);
        assertThat(num(rows.get(0), "BOND_ID")).isEqualTo(BOND_X);
        assertThat(rows.get(0).get("BASIS")).isEqualTo("SETTLEMENT");
        assertThat(num(rows.get(0), "SUMMARY_QUANTITY")).isEqualTo(49_990_000L);
        assertThat(num(rows.get(0), "POSITION_QUANTITY")).isEqualTo(50_000_000L);
    }

    // INV-02
    @Test
    @DisplayName("INV-02: 잔고 수량이 바뀌었는데 합계가 그대로면 잡는다")
    void inv02DetectsPositionChangeWithoutSummary() {
        jdbc.update("UPDATE position SET quantity = quantity + 10000000 WHERE portfolio_id = ? AND bond_id = ? AND basis = 'EXECUTION'",
                PORTFOLIO_A, BOND_X);

        List<Map<String, Object>> rows = inv02();

        assertThat(rows).hasSize(1);
        assertThat(num(rows.get(0), "BOND_ID")).isEqualTo(BOND_X);
        assertThat(rows.get(0).get("BASIS")).isEqualTo("EXECUTION");
        assertThat(num(rows.get(0), "SUMMARY_QUANTITY")).isEqualTo(40_000_000L);
        assertThat(num(rows.get(0), "POSITION_QUANTITY")).isEqualTo(50_000_000L);
    }

    // INV-02
    @Test
    @DisplayName("INV-02: 합계 행이 없거나 잔고 없는 합계 행이 있으면 잡는다")
    void inv02DetectsMissingAndOrphanSummaryRows() {
        jdbc.update("DELETE FROM bond_holding_summary WHERE bond_id = ? AND basis = 'EXECUTION'", BOND_Y);
        insertHoldingSummaryRow(BOND_Y, "SETTLEMENT", 10_000L);

        List<Map<String, Object>> rows = inv02();

        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(r -> r.get("BASIS")).containsExactly("EXECUTION", "SETTLEMENT");
        assertThat(num(rows.get(0), "SUMMARY_QUANTITY")).isZero();
        assertThat(num(rows.get(0), "POSITION_QUANTITY")).isEqualTo(5_000_000L);
        assertThat(num(rows.get(1), "SUMMARY_QUANTITY")).isEqualTo(10_000L);
        assertThat(num(rows.get(1), "POSITION_QUANTITY")).isZero();
    }
}
