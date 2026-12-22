package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * D 롤백과 같은 기준 D+1 시작의 경합(2주차 리뷰 차단 4, H3·J6 잠금 순서).
 *
 * <p>계약: 마감 시작은 직전 영업일 행과 당일 행을 날짜 오름차순으로 {@code FOR UPDATE NOWAIT} 잠근다. 롤백은 D 행을 잠그므로
 * D 롤백이 진행 중이면 D+1 시작은 409 CLOSE_ALREADY_RUNNING이다. 테스트는 결정적으로 만들기 위해 별도 커넥션(별도 트랜잭션)에서
 * D 행을 {@code FOR UPDATE}로 잡고 있는 동안 D+1 시작을 호출한다(진행 중인 D 롤백을 흉내).
 */
@DisplayName("D 롤백 · D+1 시작 잠금 경합")
class CloseLockContentionIntegrationTest extends CloseIntegrationTestBase {

    @Autowired
    DataSource dataSource;

    // 리뷰 차단 4, H3(LATER_DAY_CLOSED 검사가 경합으로 무력화되지 않게), J6 잠금 순서
    @Test
    @DisplayName("다른 트랜잭션이 D1 행을 잠근 동안 체결 D2 시작은 409 CLOSE_ALREADY_RUNNING(D2 NOT_STARTED, 마감 실행 없음), 잠금을 풀면 202로 시작된다")
    void startWaitsForPreviousDayLock() throws Exception {
        enterFlowTrades();
        long runD1 = closeExecutionDay(D1);
        closeIntake(D2);
        int runsBefore = count("SELECT COUNT(*) FROM close_execution");

        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT execution_close_status FROM business_day WHERE biz_date = DATE '2026-01-02' FOR UPDATE");
                 ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("COMPLETED");
            }

            assertProblem(postCloseRun(closeRunJson(D2, EXECUTION, "FULL")), 409, "CLOSE_ALREADY_RUNNING");
            assertThat(executionCloseStatus(D2)).isEqualTo("NOT_STARTED");
            assertThat(count("SELECT COUNT(*) FROM close_execution")).isEqualTo(runsBefore);

            holder.rollback();
        }

        long runD2 = runCloseExpectCompleted(D2, EXECUTION);
        assertThat(runD2).isNotEqualTo(runD1);
        assertThat(executionCloseStatus(D2)).isEqualTo("COMPLETED");
        // D2가 시작된 뒤에는 D1 롤백이 LATER_DAY_CLOSED로 막힌다(경합 없이 순서가 정해짐)
        assertProblem(rollback(runD1, "늦은 롤백"), 409, "LATER_DAY_CLOSED");
    }

    // J6: 당일 행 잠금도 같은 규칙
    @Test
    @DisplayName("다른 트랜잭션이 당일(D1) 행을 잠근 동안 체결 D1 시작과 D1 롤백은 409 CLOSE_ALREADY_RUNNING")
    void sameDayLockBlocksStartAndRollback() throws Exception {
        enterFlowTrades();
        closeIntake(D1);

        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT 1 FROM business_day WHERE biz_date = DATE '2026-01-02' FOR UPDATE");
                 ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
            }
            assertProblem(postCloseRun(closeRunJson(D1, EXECUTION, "FULL")), 409, "CLOSE_ALREADY_RUNNING");
            assertThat(executionCloseStatus(D1)).isEqualTo("NOT_STARTED");
            holder.rollback();
        }

        long run = runCloseExpectCompleted(D1, EXECUTION);
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT 1 FROM business_day WHERE biz_date = DATE '2026-01-02' FOR UPDATE");
                 ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
            }
            assertProblem(rollback(run, "잠금 중 롤백"), 409, "CLOSE_ALREADY_RUNNING");
            holder.rollback();
        }
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(count("SELECT COUNT(*) FROM change_audit WHERE action = 'ROLLBACK'")).isZero();
    }
}
