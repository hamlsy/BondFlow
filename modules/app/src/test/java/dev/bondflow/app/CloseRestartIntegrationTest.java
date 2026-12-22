package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;

import dev.bondflow.app.close.CloseRun;
import dev.bondflow.app.close.PrecheckService;
import dev.bondflow.app.close.SnapshotService;

/**
 * 재시작(B9 "재시작은 같은 JobExecution을 이어서 실패한 Step부터", H7 수동 재시작, openapi POST /restart).
 * 2주차 리뷰 차단 항목 1·2·3의 회귀 테스트. 손계산: golden-cases.md "S-RS".
 *
 * <p>Job 수준 실패(J6 "Job 수준 예외면 FAILED")는 SNAPSHOT 단계의 {@link SnapshotService}를 테스트 빈으로 바꿔
 * 정해진 횟수만 예외를 내서 만든다. POST_TRADES는 이미 커밋된 뒤라 재시작은 SNAPSHOT부터 이어야 하고,
 * 반영은 다시 하지 않는다(INV-04).
 */
@DisplayName("재시작 S-RS")
@Import(CloseRestartIntegrationTest.SnapshotFaultConfig.class)
class CloseRestartIntegrationTest extends CloseIntegrationTestBase {

    /** 남은 횟수만큼 스냅샷 단계에서 예외를 낸다. 0이면 원래 동작. */
    static final class FailingSnapshotService extends SnapshotService {
        final AtomicInteger failuresLeft = new AtomicInteger();

        FailingSnapshotService(JdbcTemplate jdbc, PrecheckService precheck) {
            super(jdbc, precheck);
        }

        @Override
        public int snapshot(CloseRun run, Set<Long> completedPortfolios) {
            if (failuresLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new IllegalStateException("injected snapshot fault (job-level)");
            }
            return super.snapshot(run, completedPortfolios);
        }
    }

    @TestConfiguration
    static class SnapshotFaultConfig {
        @Bean
        @Primary
        FailingSnapshotService failingSnapshotService(JdbcTemplate jdbc, PrecheckService precheck) {
            return new FailingSnapshotService(jdbc, precheck);
        }
    }

    @Autowired
    FailingSnapshotService snapshotFault;

    @BeforeEach
    @AfterEach
    void clearFault() {
        snapshotFault.failuresLeft.set(0);
    }

    private ResultActions restart(long closeRunId) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post("/api/close-runs/{id}/restart", closeRunId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"재시작\"}"));
    }

    private int activeExecutionPostings() {
        return count("SELECT COUNT(*) FROM trade_posting WHERE basis = 'EXECUTION' AND posting_status = 'ACTIVE'");
    }

    /** S-FLOW-01 거래로 체결 마감 D1을 시작해 스냅샷 단계에서 한 번 실패시킨다. FAILED 마감 실행 ID를 돌려준다. */
    private long failedExecutionCloseD1() throws Exception {
        enterFlowTrades();
        closeIntake(D1);
        snapshotFault.failuresLeft.set(1);
        DocumentContext run = runClose(D1, EXECUTION);
        assertThat((String) run.read("$.status")).as("Job 수준 실패: %s", run.jsonString()).isEqualTo("FAILED");
        assertThat(executionCloseStatus(D1)).isEqualTo("FAILED");
        assertThat(snapshots(D1, EXECUTION)).isEmpty();
        assertThat(snapshotFault.failuresLeft.get()).isZero();
        return ((Number) run.read("$.closeRunId")).longValue();
    }

    // 리뷰 차단 1, B9, INV-04
    @Test
    @DisplayName("재시작 성공: 스냅샷 단계 Job 실패로 FAILED → restart 202(같은 closeRunId) → COMPLETED, 반영 5행 그대로(중복 0), 해시 = 장애 없는 H-EXEC-0102, 스냅샷·포트폴리오 결과 존재")
    void restartAfterJobFailureCompletes() throws Exception {
        long runId = failedExecutionCloseD1();

        restart(runId)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.closeRunId").value(runId));
        DocumentContext done = awaitCloseRun(runId);

        assertThat((String) done.read("$.status")).isEqualTo("COMPLETED");
        assertThat((String) done.read("$.stateHash")).isEqualTo(H_EXEC_0102);
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(count("SELECT COUNT(*) FROM close_execution")).isEqualTo(1);
        assertThat(activeExecutionPostings()).isEqualTo(5);
        assertThat(duplicateActivePostingKeys()).isZero();
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE close_execution_id <> ?", runId)).isZero();
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
        assertThat(portfolioResult(runId, PORTFOLIO_A).get("status")).isEqualTo("COMPLETED");
        assertThat(portfolioResult(runId, PORTFOLIO_B).get("status")).isEqualTo("COMPLETED");
        assertThat(portfolioResult(runId, PORTFOLIO_B).get("stateHash")).isEqualTo(H_B_EXEC);
        assertThat(assertReconciliationPassed(D1, EXECUTION)).isEqualTo(H_EXEC_0102);
    }

    // 리뷰 차단 2, A2, H3
    @Test
    @DisplayName("롤백된 FAILED 실행: FAILED 롤백은 해시를 마감 전(빈 잔고)으로 되돌리고, 그 실행의 restart는 409 CLOSE_NOT_FAILED(업무일 NOT_STARTED·반영 0 유지). 새 FULL 완료 뒤에도 옛 실행 restart는 409, 스냅샷·해시 불변")
    void rolledBackFailedRunCannotRestart() throws Exception {
        long failedRun = failedExecutionCloseD1();

        rollback(failedRun, "실패 실행 롤백")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executionCloseStatus").value("NOT_STARTED"));
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(ExpectedStateHash.EMPTY);
        assertThat(positions(EXECUTION)).isEmpty();
        assertThat(activeExecutionPostings()).isZero();

        assertProblem(restart(failedRun), 409, "CLOSE_NOT_FAILED");
        assertThat(executionCloseStatus(D1)).isEqualTo("NOT_STARTED");
        assertThat(activeExecutionPostings()).isZero();
        assertThat(positions(EXECUTION)).isEmpty();

        long newRun = runCloseExpectCompleted(D1, EXECUTION);
        assertThat(newRun).isNotEqualTo(failedRun);
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(H_EXEC_0102);

        assertProblem(restart(failedRun), 409, "CLOSE_NOT_FAILED");
        Thread.sleep(1_000); // 잘못 띄운 재시작이 있다면 끝날 시간을 준다
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(H_EXEC_0102);
        assertThat(snapshots(D1, EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
        assertThat(count("SELECT COUNT(*) FROM position_day_snapshot WHERE close_execution_id = ?", newRun))
                .isEqualTo(3);
        assertThat(activeExecutionPostings()).isEqualTo(5);
        assertThat(duplicateActivePostingKeys()).isZero();
    }

    // 리뷰 차단 3, B9 (같은 업무일 동시 실행 방지)
    @Test
    @DisplayName("동시 재시작 2건: 정확히 하나만 202, 다른 하나는 409(CLOSE_ALREADY_RUNNING 또는 CLOSE_NOT_FAILED), 최종 COMPLETED가 FAILED로 덮어쓰이지 않고 중복 반영 0")
    void concurrentRestartsRunOnce() throws Exception {
        long runId = failedExecutionCloseD1();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Callable<MockHttpServletResponse> call = () -> {
            ready.countDown();
            go.await(10, TimeUnit.SECONDS);
            return restart(runId).andReturn().getResponse();
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<MockHttpServletResponse> responses = new ArrayList<>();
        try {
            Future<MockHttpServletResponse> f1 = pool.submit(call);
            Future<MockHttpServletResponse> f2 = pool.submit(call);
            ready.await(10, TimeUnit.SECONDS);
            go.countDown();
            responses.add(f1.get(30, TimeUnit.SECONDS));
            responses.add(f2.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        assertThat(responses.stream().filter(r -> r.getStatus() == 202)).as("202 응답").hasSize(1);
        List<MockHttpServletResponse> rejected = responses.stream().filter(r -> r.getStatus() == 409).toList();
        assertThat(rejected).as("409 응답").hasSize(1);
        assertThat((String) JsonPath.read(rejected.get(0).getContentAsString(), "$.code"))
                .isIn("CLOSE_ALREADY_RUNNING", "CLOSE_NOT_FAILED");

        assertThat((String) awaitCloseRun(runId).read("$.status")).isEqualTo("COMPLETED");
        Thread.sleep(1_000); // 진 쪽 요청이 뒤늦게 FAILED로 덮어쓰지 않는지 본다
        assertThat((String) getJson("/api/close-runs/{id}", runId).read("$.status")).isEqualTo("COMPLETED");
        assertThat(executionCloseStatus(D1)).isEqualTo("COMPLETED");
        assertThat(activeExecutionPostings()).isEqualTo(5);
        assertThat(duplicateActivePostingKeys()).isZero();
        assertThat(stateHash(EXECUTION, D1)).isEqualTo(H_EXEC_0102);
    }
}
