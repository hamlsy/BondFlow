package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * V2 스키마 제약이 핵심 규칙을 DB 수준에서 지키는지 확인한다.
 * A2(반영 행 삭제 금지, ACTIVE 행만 유니크), I2/INV-17(잔고 음수 불가), H2/INV-15(결제 마감은 체결 마감 COMPLETED 뒤).
 */
@DisplayName("V2 스키마 제약")
class SchemaConstraintIntegrationTest extends OracleIntegrationTestBase {

    static final long TRADE = 9_400_101L;
    static final long CE_1 = 9_500_101L;
    static final long CE_2 = 9_500_102L;
    static final long CE_3 = 9_500_103L;

    @BeforeEach
    void insertTradeAndCloseExecutions() {
        insertTradeRow(TRADE, "C-T1", PORTFOLIO_A, BOND_X, "BUY", "T0", "2026-01-02", 10_000_000L, "10000.000");
        insertCloseExecutionRow(CE_1, "2026-01-02", "EXECUTION", "FAILED");
        insertCloseExecutionRow(CE_2, "2026-01-02", "EXECUTION", "FAILED");
        insertCloseExecutionRow(CE_3, "2026-01-02", "EXECUTION", "COMPLETED");
    }

    // INV-04 기반 (A2 유효 행 조건부 유니크)
    @Test
    @DisplayName("같은 (거래, 기준, 종류)의 ACTIVE 반영을 두 번 넣으면 유니크 인덱스가 막는다")
    void duplicateActiveTradePostingIsRejected() {
        insertTradePostingRow(9_600_101L, TRADE, "EXECUTION", "ACTIVE", null, CE_3, 10_000_000L, 10_000_000L);

        assertThatThrownBy(() ->
                insertTradePostingRow(9_600_102L, TRADE, "EXECUTION", "ACTIVE", null, CE_3, 10_000_000L, 10_000_000L))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE trade_id = ?", TRADE)).isEqualTo(1);
    }

    // INV-04 기반 (A2)
    @Test
    @DisplayName("ROLLED_BACK 반영은 같은 키로 여러 행이 ACTIVE 1행과 공존한다")
    void rolledBackPostingsCoexistWithActive() {
        insertTradePostingRow(9_600_111L, TRADE, "EXECUTION", "ROLLED_BACK", CE_1, CE_1, 10_000_000L, 10_000_000L);
        insertTradePostingRow(9_600_112L, TRADE, "EXECUTION", "ROLLED_BACK", CE_2, CE_2, 10_000_000L, 10_000_000L);

        assertThatCode(() ->
                insertTradePostingRow(9_600_113L, TRADE, "EXECUTION", "ACTIVE", null, CE_3, 10_000_000L, 10_000_000L))
                .doesNotThrowAnyException();
        // 다른 기준(SETTLEMENT)의 ACTIVE는 별개 키다
        assertThatCode(() ->
                insertTradePostingRow(9_600_114L, TRADE, "SETTLEMENT", "ACTIVE", null, CE_3, 10_000_000L, 10_000_000L))
                .doesNotThrowAnyException();
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE trade_id = ?", TRADE)).isEqualTo(4);
    }

    // INV-04 기반 (A2) 현금흐름 반영도 같은 규칙
    @Test
    @DisplayName("같은 (포트폴리오, 채권, 이표 회차, 종류, 기준)의 ACTIVE 현금흐름 반영 중복은 막히고 ROLLED_BACK은 공존한다")
    void cashflowPostingActiveUniqueness() {
        String insert = """
                INSERT INTO cashflow_posting (cashflow_posting_id, portfolio_id, bond_id, coupon_seq, event_type, basis,
                    payment_date, base_quantity, coupon_amount, principal_amount, quantity_delta, book_amount_delta,
                    posting_status, rolled_back_by, close_execution_id)
                VALUES (?, ?, ?, 2, 'COUPON', 'SETTLEMENT', DATE '2026-03-16', 10000000, 175000, 0, 0, 0, ?, ?, ?)
                """;
        jdbc.update(insert, 9_700_101L, PORTFOLIO_A, BOND_X, "ROLLED_BACK", CE_1, CE_1);
        jdbc.update(insert, 9_700_102L, PORTFOLIO_A, BOND_X, "ACTIVE", null, CE_3);

        assertThatThrownBy(() -> jdbc.update(insert, 9_700_103L, PORTFOLIO_A, BOND_X, "ACTIVE", null, CE_3))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // INV-17 (I2: 어떤 잔고도 음수 불가)
    @Test
    @DisplayName("체결·결제 어느 기준이든 잔고 수량이나 장부금액이 음수면 DB가 거부한다")
    void negativePositionIsRejected() {
        assertThatThrownBy(() -> insertPositionRow(PORTFOLIO_A, BOND_X, "EXECUTION", -10_000L, 0L))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertPositionRow(PORTFOLIO_A, BOND_X, "SETTLEMENT", -10_000L, 0L))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertPositionRow(PORTFOLIO_A, BOND_X, "SETTLEMENT", 10_000L, -1L))
                .isInstanceOf(DataIntegrityViolationException.class);
        // 수량 0이면 장부금액도 0
        assertThatThrownBy(() -> insertPositionRow(PORTFOLIO_A, BOND_X, "EXECUTION", 0L, 1L))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertHoldingSummaryRow(BOND_X, "EXECUTION", -1L))
                .isInstanceOf(DataIntegrityViolationException.class);

        insertPositionRow(PORTFOLIO_A, BOND_X, "EXECUTION", 10_000L, 10_000L);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE position SET quantity = quantity - 20000, book_amount = 0 WHERE portfolio_id = ? AND bond_id = ? AND basis = 'EXECUTION'",
                PORTFOLIO_A, BOND_X))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // INV-15 (H2: 결제 마감 D는 체결 마감 D가 COMPLETED일 때만)
    @Test
    @DisplayName("체결 마감이 COMPLETED가 아닌 날의 결제 마감 상태를 바꾸면 CHECK가 거부하고, COMPLETED면 허용한다")
    void settlementCloseRequiresCompletedExecutionClose() {
        for (String executionStatus : new String[] {"NOT_STARTED", "RUNNING", "PARTIAL", "FAILED"}) {
            setExecutionCloseStatus("2026-01-05", executionStatus);
            assertThatThrownBy(() -> jdbc.update(
                    "UPDATE business_day SET settlement_close_status = 'RUNNING' WHERE biz_date = DATE '2026-01-05'"))
                    .as("execution_close_status=%s", executionStatus)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        setExecutionCloseStatus("2026-01-05", "COMPLETED");
        assertThatCode(() -> jdbc.update(
                "UPDATE business_day SET settlement_close_status = 'RUNNING' WHERE biz_date = DATE '2026-01-05'"))
                .doesNotThrowAnyException();
        // 결제 마감이 시작된 뒤 체결 마감만 되돌리는 것도 막힌다(역순 롤백)
        assertThatThrownBy(() -> setExecutionCloseStatus("2026-01-05", "NOT_STARTED"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
