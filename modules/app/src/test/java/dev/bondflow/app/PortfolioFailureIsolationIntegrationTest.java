package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.DocumentContext;

import dev.bondflow.app.ExpectedStateHash.Row;
import dev.bondflow.app.close.PostingFaultInjector;

/**
 * 반영 중 예외로 실패한 포트폴리오의 격리(S-ISO FAILED). 손계산: docs/conventions/golden-cases.md "S-ISO".
 *
 * <p>J6 "장애 주입": {@link PostingFaultInjector}를 테스트 빈으로 바꿔 특정 포트폴리오·거래의 반영 직전에 예외를 낸다.
 * J6 "포트폴리오 격리": 한 포트폴리오의 예외는 그 포트폴리오만 FAILED, 나머지는 계속, 업무일 PARTIAL.
 * 필수 테스트 5: INV-06(FAILED). INV-04: 실패 뒤 부분 재마감의 중복 반영 0.
 */
@DisplayName("포트폴리오 격리(반영 실패)와 재시작 거부")
@Import(PortfolioFailureIsolationIntegrationTest.FaultConfig.class)
class PortfolioFailureIsolationIntegrationTest extends CloseIntegrationTestBase {

    /** 지정한 포트폴리오·거래의 반영 직전에 예외를 낸다. 기본은 아무것도 하지 않는다. */
    static final class ControllableFaultInjector implements PostingFaultInjector {
        final Set<Long> failingPortfolios = ConcurrentHashMap.newKeySet();
        final Set<Long> failingTrades = ConcurrentHashMap.newKeySet();
        /** "basis|portfolioId|bondId" 형식. 현금흐름 반영 직전에 예외(3주차). */
        final Set<String> failingCashflows = ConcurrentHashMap.newKeySet();

        @Override
        public void beforeCashflow(String basis, long portfolioId, long bondId) {
            if (failingPortfolios.contains(portfolioId) || failingCashflows.contains(basis + "|" + portfolioId + "|" + bondId)) {
                throw new IllegalStateException("injected cashflow fault: " + basis + " " + portfolioId + " " + bondId);
            }
        }

        @Override
        public void beforePost(String basis, long portfolioId, long tradeId) {
            if (failingPortfolios.contains(portfolioId) || failingTrades.contains(tradeId)) {
                throw new IllegalStateException("injected posting fault: " + basis + " " + portfolioId + " " + tradeId);
            }
        }

        void clear() {
            failingPortfolios.clear();
            failingTrades.clear();
            failingCashflows.clear();
        }
    }

    @TestConfiguration
    static class FaultConfig {
        @Bean
        @Primary
        ControllableFaultInjector controllableFaultInjector() {
            return new ControllableFaultInjector();
        }
    }

    @Autowired
    ControllableFaultInjector faults;

    @BeforeEach
    @AfterEach
    void clearFaults() {
        faults.clear();
    }

    /** A의 정상 거래 2건: F-A1 BUY X T0 10,000,000 @10050, F-A2 BUY X T0 5,000,000 @10000. */
    private void enterTradesForA() throws Exception {
        enterTrade("F-A2", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 5_000_000L, "10000.000");
        enterTrade("F-A1", PORTFOLIO_A, BOND_X, "BUY", D1, "T0", 10_000_000L, "10050.000");
    }

    static final Row A_AFTER_RECLOSE = Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 15_000_000L, 15_050_000L, "2026-01-02");

    private ResultActions restart(long closeRunId) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post("/api/close-runs/{id}/restart", closeRunId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"재시작\"}"));
    }

    // 필수 테스트 5, INV-06 (FAILED)
    @Test
    @DisplayName("INV-06: A 반영 중 예외로 A만 FAILED, B의 반영·잔고·포트폴리오 해시는 A 없이 마감한 결과와 같고 업무일 PARTIAL·heldPortfolioCount 1")
    void failedPortfolioDoesNotAffectOthers() throws Exception {
        // 1) A 없이 마감
        enterIsolationTradesForB();
        closeIntake(D1);
        long baselineRun = runCloseExpectCompleted(D1, EXECUTION);
        List<Row> baselineRows = positions(EXECUTION, PORTFOLIO_B);
        Object baselineHash = portfolioResult(baselineRun, PORTFOLIO_B).get("stateHash");
        long baselineI1 = asLong(activePosting("I-B1", EXECUTION), "AMOUNT_DELTA");
        long baselineI2 = asLong(activePosting("I-B2", EXECUTION), "AMOUNT_DELTA");
        assertThat(baselineHash).isEqualTo(H_B_EXEC);

        // 2) A의 반영이 실패하는 마감
        resetDatabase();
        enterTradesForA();
        enterIsolationTradesForB();
        closeIntake(D1);
        faults.failingPortfolios.add(PORTFOLIO_A);
        DocumentContext run = runClose(D1, EXECUTION);
        long runId = ((Number) run.read("$.closeRunId")).longValue();

        assertThat((String) run.read("$.status")).isEqualTo("PARTIAL");
        assertThat(((Number) run.read("$.heldPortfolioCount")).intValue()).isEqualTo(1);
        assertThat(executionCloseStatus(D1)).isEqualTo("PARTIAL");
        Map<String, Object> a = portfolioResult(runId, PORTFOLIO_A);
        assertThat(a.get("status")).isEqualTo("FAILED");
        assertThat(precheckErrors(runId)).isEmpty();
        // 첫 거래 반영 직전에 실패했으므로 A에는 반영·잔고가 없다
        assertThat(count("""
                SELECT COUNT(*) FROM trade_posting tp JOIN trade_intake t ON t.trade_id = tp.trade_id
                 WHERE t.portfolio_id = ? AND tp.posting_status = 'ACTIVE'
                """, PORTFOLIO_A)).isZero();
        assertThat(positions(EXECUTION, PORTFOLIO_A)).isEmpty();

        Map<String, Object> b = portfolioResult(runId, PORTFOLIO_B);
        assertThat(b.get("status")).isEqualTo("COMPLETED");
        assertThat(b.get("stateHash")).isEqualTo(baselineHash);
        assertThat(positions(EXECUTION, PORTFOLIO_B)).containsExactlyElementsOf(baselineRows);
        assertThat(asLong(activePosting("I-B1", EXECUTION), "AMOUNT_DELTA")).isEqualTo(baselineI1);
        assertThat(asLong(activePosting("I-B2", EXECUTION), "AMOUNT_DELTA")).isEqualTo(baselineI2);
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(baselineRows);
        assertReconciliationPassed(D1, EXECUTION);
    }

    // INV-04 (부분 재마감 멱등), J6 "멱등 반영: 재시작·부분 재마감은 남은 거래만 반영"
    @Test
    @DisplayName("INV-04: A의 두 번째 거래 반영 중 실패 → 장애 제거 → PARTIAL [A] 재마감하면 A의 거래마다 ACTIVE 반영 1행, 잔고는 손계산과 같고 업무일 COMPLETED")
    void partialRecloseAfterFailureHasNoDuplicates() throws Exception {
        enterTradesForA();
        enterIsolationTradesForB();
        closeIntake(D1);
        long second = tradeIdOf("F-A2"); // 정렬상 F-A1 다음
        faults.failingTrades.add(second);

        DocumentContext first = runClose(D1, EXECUTION);
        assertThat((String) first.read("$.status")).isEqualTo("PARTIAL");
        assertThat(portfolioResult(((Number) first.read("$.closeRunId")).longValue(), PORTFOLIO_A).get("status"))
                .isEqualTo("FAILED");
        assertThat(activePostingCount(second, EXECUTION)).isZero();
        assertReconciliationPassed(D1, EXECUTION);

        faults.clear();
        DocumentContext partial = runPartialClose(D1, EXECUTION, PORTFOLIO_A);
        assertThat((String) partial.read("$.status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");

        assertThat(activePostingCount(tradeIdOf("F-A1"), EXECUTION)).isEqualTo(1);
        assertThat(activePostingCount(second, EXECUTION)).isEqualTo(1);
        assertThat(duplicateActivePostingKeys()).isZero();
        assertThat(positions(EXECUTION, PORTFOLIO_A)).containsExactly(A_AFTER_RECLOSE);
        assertThat(positions(EXECUTION, PORTFOLIO_B)).containsExactlyElementsOf(isolationBExecutionRows());
        assertThat(snapshots(D1, EXECUTION)).contains(A_AFTER_RECLOSE);
        assertReconciliationPassed(D1, EXECUTION);
        assertNoNegativePositions();
    }

    // J6 "O1 정정 예외: 체결 마감에서 HELD·FAILED된 포트폴리오"
    @Test
    @DisplayName("FAILED 포트폴리오도 O1 정정 대상: 입력 마감(CLOSED) 뒤 사유와 함께 취소되고, PARTIAL [A]는 남은 거래만 반영")
    void failedPortfolioAllowsCorrection() throws Exception {
        enterTradesForA();
        enterIsolationTradesForB();
        closeIntake(D1);
        faults.failingPortfolios.add(PORTFOLIO_A);
        runClose(D1, EXECUTION);
        faults.clear();

        assertProblem(cancelTrade(tradeIdOf("F-A2"), null), 422, "REASON_REQUIRED");
        cancelTrade(tradeIdOf("F-A2"), "실패 포트폴리오 정정").andExpect(status().isOk());

        runPartialClose(D1, EXECUTION, PORTFOLIO_A);
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(positions(EXECUTION, PORTFOLIO_A)).containsExactly(
                Row.of(PORTFOLIO_A, BOND_X, EXECUTION, 10_000_000L, 10_050_000L, "2026-01-02"));
        assertThat(activePostingCount(tradeIdOf("F-A2"), EXECUTION)).isZero();
        assertReconciliationPassed(D1, EXECUTION);
    }

    /*
     * 재시작(B9, openapi restart). J6상 포트폴리오 예외는 마감 실행 FAILED가 아니라 포트폴리오 FAILED(업무일 PARTIAL)다.
     * Job 수준 FAILED를 테스트에서 만들 장애 주입 지점이 계약에 없으므로(PostingFaultInjector는 포트폴리오 예외만 낸다),
     * 2주차에는 FAILED가 아닌 마감 실행의 재시작 거부만 검증한다. 재시작 성공 경로는 INV-13(6주차, kill -9)에서 검증한다.
     */
    @Test
    @DisplayName("재시작: 포트폴리오 실패로 PARTIAL인 마감 실행과 COMPLETED 마감 실행은 409 CLOSE_NOT_FAILED, 상태·반영 변화 없음")
    void restartRequiresFailedRun() throws Exception {
        enterTradesForA();
        enterIsolationTradesForB();
        closeIntake(D1);
        faults.failingPortfolios.add(PORTFOLIO_A);
        long partialRun = ((Number) runClose(D1, EXECUTION).read("$.closeRunId")).longValue();
        faults.clear();
        int postings = count("SELECT COUNT(*) FROM trade_posting");

        assertProblem(restart(partialRun), 409, "CLOSE_NOT_FAILED");
        assertThat((String) getJson("/api/close-runs/{id}", partialRun).read("$.status")).isEqualTo("PARTIAL");
        assertThat(executionCloseStatus(D1)).isEqualTo("PARTIAL");
        assertThat(count("SELECT COUNT(*) FROM trade_posting")).isEqualTo(postings);

        long completedRun = ((Number) runPartialClose(D1, EXECUTION, PORTFOLIO_A).read("$.closeRunId")).longValue();
        assertProblem(restart(completedRun), 409, "CLOSE_NOT_FAILED");
        assertProblem(restart(987_654_321L), 404, "NOT_FOUND");
    }
}
