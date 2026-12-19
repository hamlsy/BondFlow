package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 대사 SQL INV-03(tests/sql/inv03_snapshot_equals_position.sql). 결과 0행 = 통과. 필수 테스트 3.
 *
 * <p>픽스처 R-FIX-02: 마감 없이 업무일 상태·스냅샷·잔고를 손으로 맞춰 넣은 일관 상태(golden-cases.md "R-FIX-02").
 * 이어서 실제 마감을 돌린 뒤 같은 SQL이 0행인지, 잔고를 어긋나게 하면 잡는지 본다.
 */
@DisplayName("대사 SQL INV-03")
class SnapshotReconciliationSqlIntegrationTest extends CloseIntegrationTestBase {

    static final String INV03 = readReconciliationSql("inv03_snapshot_equals_position.sql");

    static final long CE_EXEC_D1 = 9_500_101L;
    static final long CE_EXEC_D2 = 9_500_102L;
    static final long CE_SETTLE_D1 = 9_500_103L;

    private List<Map<String, Object>> inv03() {
        return jdbc.queryForList(INV03);
    }

    private void insertSnapshotRow(String bizDate, long portfolioId, long bondId, String basis, long quantity,
                                   long bookAmount, String avg, long accrued, long closeExecutionId) {
        jdbc.update("""
                INSERT INTO position_day_snapshot (biz_date, portfolio_id, bond_id, basis, quantity, book_amount,
                                                   avg_acquired_date, accrued_interest, close_execution_id)
                VALUES (TO_DATE(?, 'YYYY-MM-DD'), ?, ?, ?, ?, ?, TO_DATE(?, 'YYYY-MM-DD'), ?, ?)
                """, bizDate, portfolioId, bondId, basis, quantity, bookAmount, avg, accrued, closeExecutionId);
    }

    private void insertPosition(long portfolioId, long bondId, String basis, long quantity, long bookAmount,
                                String avg) {
        jdbc.update("""
                INSERT INTO position (portfolio_id, bond_id, basis, quantity, book_amount, avg_acquired_date)
                VALUES (?, ?, ?, ?, ?, TO_DATE(?, 'YYYY-MM-DD'))
                """, portfolioId, bondId, basis, quantity, bookAmount, avg);
    }

    @Nested
    @DisplayName("R-FIX-02 픽스처")
    class Fixture {

        /** 체결 D1·D2 COMPLETED, 결제 D1 COMPLETED. 검사 대상은 (D2, EXECUTION)과 (D1, SETTLEMENT). */
        void insertConsistentFixture() {
            setExecutionCloseStatus(D1, "COMPLETED");
            setExecutionCloseStatus(D2, "COMPLETED");
            jdbc.update("UPDATE business_day SET settlement_close_status = 'COMPLETED' WHERE biz_date = DATE '2026-01-02'");
            insertCloseExecutionRow(CE_EXEC_D1, D1, EXECUTION, "COMPLETED");
            insertCloseExecutionRow(CE_EXEC_D2, D2, EXECUTION, "COMPLETED");
            insertCloseExecutionRow(CE_SETTLE_D1, D1, SETTLEMENT, "COMPLETED");

            insertPosition(PORTFOLIO_A, BOND_X, EXECUTION, 20_000_000L, 20_100_000L, "2026-01-02");
            insertPosition(PORTFOLIO_A, BOND_Y, EXECUTION, 0L, 0L, null);
            insertPosition(PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-05");
            insertPosition(PORTFOLIO_A, BOND_X, SETTLEMENT, 30_000_000L, 30_150_000L, "2026-01-02");

            // D2 체결 스냅샷 = 현재 체결 잔고 (수량 0 행 포함)
            insertSnapshotRow(D2, PORTFOLIO_A, BOND_X, EXECUTION, 20_000_000L, 20_100_000L, "2026-01-02", 1L, CE_EXEC_D2);
            insertSnapshotRow(D2, PORTFOLIO_A, BOND_Y, EXECUTION, 0L, 0L, null, 0L, CE_EXEC_D2);
            insertSnapshotRow(D2, PORTFOLIO_B, BOND_Y, EXECUTION, 5_000_000L, 5_000_000L, "2026-01-05", 1L, CE_EXEC_D2);
            // D1 체결 스냅샷은 그 뒤 D2가 마감됐으므로 현재 잔고와 달라도 검사하지 않는다
            insertSnapshotRow(D1, PORTFOLIO_A, BOND_X, EXECUTION, 30_000_000L, 30_150_000L, "2026-01-02", 1L, CE_EXEC_D1);
            // D1 결제 스냅샷 = 현재 결제 잔고
            insertSnapshotRow(D1, PORTFOLIO_A, BOND_X, SETTLEMENT, 30_000_000L, 30_150_000L, "2026-01-02", 1L,
                    CE_SETTLE_D1);
        }

        // INV-03
        @Test
        @DisplayName("INV-03: 검사 대상 업무일 스냅샷이 잔고와 같으면 0행 (지난 날 스냅샷 차이·경과이자는 보지 않음)")
        void consistentFixturePasses() {
            insertConsistentFixture();
            assertThat(inv03()).isEmpty();
        }

        // INV-03
        @Test
        @DisplayName("INV-03: 스냅샷 수량이 잔고와 다르면 그 (업무일, 기준, 포트폴리오, 채권) 1행")
        void detectsQuantityMismatch() {
            insertConsistentFixture();
            jdbc.update("""
                    UPDATE position_day_snapshot SET quantity = 19990000
                     WHERE biz_date = DATE '2026-01-05' AND portfolio_id = ? AND bond_id = ? AND basis = 'EXECUTION'
                    """, PORTFOLIO_A, BOND_X);

            List<Map<String, Object>> rows = inv03();
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).get("BASIS")).isEqualTo(EXECUTION);
            assertThat(asLong(rows.get(0), "PORTFOLIO_ID")).isEqualTo(PORTFOLIO_A);
            assertThat(asLong(rows.get(0), "BOND_ID")).isEqualTo(BOND_X);
            assertThat(asLong(rows.get(0), "SNAPSHOT_QUANTITY")).isEqualTo(19_990_000L);
            assertThat(asLong(rows.get(0), "POSITION_QUANTITY")).isEqualTo(20_000_000L);
        }

        // INV-03 (취득일은 상태 해시에 들어가므로 대사도 본다)
        @Test
        @DisplayName("INV-03: 취득일이 한쪽만 NULL이거나 날짜가 다르면 잡는다")
        void detectsAcquiredDateMismatch() {
            insertConsistentFixture();
            jdbc.update("""
                    UPDATE position_day_snapshot SET avg_acquired_date = NULL
                     WHERE biz_date = DATE '2026-01-05' AND portfolio_id = ? AND bond_id = ?
                    """, PORTFOLIO_B, BOND_Y);
            jdbc.update("""
                    UPDATE position SET avg_acquired_date = DATE '2026-01-03'
                     WHERE portfolio_id = ? AND bond_id = ? AND basis = 'SETTLEMENT'
                    """, PORTFOLIO_A, BOND_X);

            // 정렬은 (biz_date, basis, ...): 결제 D1이 체결 D2보다 앞
            List<Map<String, Object>> rows = inv03();
            assertThat(rows).extracting(r -> r.get("BASIS") + "|" + asLong(r, "PORTFOLIO_ID") + "|" + asLong(r, "BOND_ID"))
                    .containsExactly(
                            "SETTLEMENT|" + PORTFOLIO_A + "|" + BOND_X,
                            "EXECUTION|" + PORTFOLIO_B + "|" + BOND_Y);
        }

        // INV-03, J6 (스냅샷 = POSITION 행 전부)
        @Test
        @DisplayName("INV-03: 수량 0 잔고 행의 스냅샷이 빠지거나, 잔고 없는 스냅샷 행이 있으면 각각 1행")
        void detectsMissingAndOrphanRows() {
            insertConsistentFixture();
            jdbc.update("""
                    DELETE FROM position_day_snapshot
                     WHERE biz_date = DATE '2026-01-05' AND portfolio_id = ? AND bond_id = ?
                    """, PORTFOLIO_A, BOND_Y);
            insertSnapshotRow(D2, PORTFOLIO_B, BOND_X, EXECUTION, 10_000L, 10_000L, "2026-01-05", 0L, CE_EXEC_D2);

            List<Map<String, Object>> rows = inv03();
            assertThat(rows).hasSize(2);
            assertThat(rows.get(0).get("SNAPSHOT_QUANTITY")).isNull();
            assertThat(asLong(rows.get(0), "POSITION_QUANTITY")).isZero();
            assertThat(asLong(rows.get(1), "SNAPSHOT_QUANTITY")).isEqualTo(10_000L);
            assertThat(rows.get(1).get("POSITION_QUANTITY")).isNull();
        }

        // openapi /api/reconciliation: INV-03은 그 기준의 마지막 COMPLETED 업무일에서만
        @Test
        @DisplayName("INV-03: 그 기준의 뒤 날(D3)이 시작됐으면(PARTIAL) 그 기준은 검사하지 않는다")
        void skipsBasisWhenLaterDayStarted() {
            insertConsistentFixture();
            jdbc.update("UPDATE position SET quantity = 25000000, book_amount = 25000000 WHERE portfolio_id = ? AND bond_id = ? AND basis = 'EXECUTION'",
                    PORTFOLIO_A, BOND_X);
            assertThat(inv03()).hasSize(1);

            setExecutionCloseStatus(D3, "PARTIAL");
            assertThat(inv03()).isEmpty();
        }
    }

    // INV-03, 필수 테스트 3 (실제 마감)
    @Test
    @DisplayName("INV-03: 실제 체결·결제 마감 뒤 대사 SQL 0행, 마감 뒤 잔고를 바꾸면 1행")
    void realCloseSatisfiesInv03() throws Exception {
        enterFlowTrades();
        closeExecutionDay(D1);
        runCloseExpectCompleted(D1, SETTLEMENT);

        assertThat(inv03()).isEmpty();

        jdbc.update("UPDATE position SET book_amount = book_amount - 1 WHERE portfolio_id = ? AND bond_id = ? AND basis = 'SETTLEMENT'",
                PORTFOLIO_B, BOND_X);
        List<Map<String, Object>> rows = inv03();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("BASIS")).isEqualTo(SETTLEMENT);
        assertThat(asLong(rows.get(0), "SNAPSHOT_BOOK_AMOUNT")).isEqualTo(10_150_000L);
        assertThat(asLong(rows.get(0), "POSITION_BOOK_AMOUNT")).isEqualTo(10_149_999L);
    }
}
