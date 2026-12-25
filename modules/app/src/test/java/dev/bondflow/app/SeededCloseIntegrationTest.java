package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.seed.SeedCalendar;
import dev.bondflow.seed.SeedConfig;
import dev.bondflow.seed.SeedData;
import dev.bondflow.seed.SeedGenerator;
import dev.bondflow.seed.SeedLoader;

/**
 * 합성 데이터(tools/seed)를 적재해 20영업일 체결·결제 마감을 끝까지 돌린다. H9·L(작은 규모: 거래 2,000, 포트폴리오 10, 채권 100).
 *
 * <p>공용 베이스는 테스트마다 기준 정보 픽스처(참여자 1, 포트폴리오 3, 채권 3과 일정)를 다시 넣는다. SeedLoader는
 * 비어 있지 않은 스키마를 거부하므로, 여기서는 베이스의 정리 뒤에 같은 FK 순서로 픽스처 행까지 지운다.
 * business_day 행은 앱 기동 시 캘린더로 만든 것을 그대로 쓴다(베이스가 상태를 OPEN/NOT_STARTED로 되돌림).
 *
 * <p>근거: L5(보류가 없게 매도 생성), K1·K4(상환), B6(이표), INV-01·02·03(매일 대사), INV-14.
 */
@DisplayName("합성 데이터 적재 후 20일 마감")
class SeededCloseIntegrationTest extends OracleIntegrationTestBase {

    private static final List<String> FIXTURE_TABLES = List.of(
            "trade_intake", "bond_coupon_schedule", "bond_instrument", "portfolio", "participant");

    @Autowired
    DataSource dataSource;

    @BeforeEach
    void removeReferenceFixtures() {
        // 베이스 resetDatabase가 거래·반영·감사·잔고를 이미 지웠다. 남은 기준 정보 픽스처를 FK 순서로 지운다.
        for (String table : FIXTURE_TABLES) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("거래 2,000건(포트폴리오 10, 채권 100) 적재 → 20일 모두 체결·결제 마감 COMPLETED, HELD·FAILED 0, 매일 대사 통과, 상환·이표 각 1건 이상. 다시 적재하면 IllegalStateException")
    void seededTwentyDaysCloseCleanly() throws Exception {
        SeedCalendar calendar = SeedCalendar.load();
        SeedData data = SeedGenerator.generate(new SeedConfig(42, 2_000, 10, 100), calendar);
        SeedLoader loader = new SeedLoader(dataSource);
        loader.load(data, "test-commit");

        assertThat(count("SELECT COUNT(*) FROM trade_intake")).isEqualTo(2_000);
        assertThat(count("SELECT COUNT(*) FROM portfolio")).isEqualTo(10);
        assertThat(count("SELECT COUNT(*) FROM bond_instrument")).isEqualTo(100);
        assertThat(count("SELECT COUNT(*) FROM change_audit WHERE action = 'SEED'")).isEqualTo(1);
        assertThat(data.days()).hasSize(20);

        for (LocalDate day : data.days()) {
            String d = day.toString();
            long exec = closeExecutionDay(d);
            assertNoHeldOrFailed(exec, d, EXECUTION);
            assertReconciliationPassed(d, EXECUTION);

            long settle = runCloseExpectCompleted(d, SETTLEMENT);
            assertNoHeldOrFailed(settle, d, SETTLEMENT);
            assertReconciliationPassed(d, SETTLEMENT);
            assertThat(executionCloseStatus(d)).isEqualTo("COMPLETED");
            assertThat(settlementCloseStatus(d)).isEqualTo("COMPLETED");
        }

        assertThat(count("SELECT COUNT(*) FROM precheck_error")).isZero();
        assertThat(count("SELECT COUNT(*) FROM close_portfolio_result WHERE status IN ('HELD', 'FAILED')")).isZero();
        assertThat(count("SELECT COUNT(*) FROM cashflow_posting WHERE event_type = 'REDEMPTION' AND posting_status = 'ACTIVE'"))
                .as("기간 안 만기 상환").isPositive();
        assertThat(count("SELECT COUNT(*) FROM cashflow_posting WHERE event_type = 'COUPON' AND posting_status = 'ACTIVE'"))
                .as("이표").isPositive();
        assertNoNegativePositions();

        assertThatThrownBy(() -> loader.load(data, "test-commit")).isInstanceOf(IllegalStateException.class);
        assertThat(count("SELECT COUNT(*) FROM trade_intake")).isEqualTo(2_000);
        assertThat(count("SELECT COUNT(*) FROM change_audit WHERE action = 'SEED'")).isEqualTo(1);
    }

    private void assertNoHeldOrFailed(long closeRunId, String day, String basis) throws Exception {
        DocumentContext run = getJson("/api/close-runs/{id}", closeRunId);
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).as("%s %s 보류·실패", day, basis).isZero();
    }

    private void assertNoNegativePositions() {
        assertThat(count("SELECT COUNT(*) FROM position WHERE quantity < 0 OR book_amount < 0")).isZero();
    }
}
