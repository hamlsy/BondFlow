package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import com.jayway.jsonpath.JsonPath;

/**
 * 같은 업무일·같은 기준의 동시 마감 시작(B9, J6 잠금 순서: business_day 행 FOR UPDATE NOWAIT).
 * 두 번째 시작은 409 CLOSE_ALREADY_RUNNING(잠금 경합) 또는 CLOSE_NOT_STARTABLE(첫 시작이 상태를 바꾼 뒤)이다.
 * 어느 쪽이든 마감 실행은 하나만 만들어지고 반영은 거래당 1행이어야 한다(INV-04).
 */
@DisplayName("동시 마감 시작")
class CloseConcurrencyIntegrationTest extends CloseIntegrationTestBase {

    private static final List<String> REJECT_CODES = List.of("CLOSE_ALREADY_RUNNING", "CLOSE_NOT_STARTABLE");

    // B9, INV-04
    @Test
    @DisplayName("같은 날 같은 기준 마감을 동시에 두 번 시작하면 하나만 202, 다른 하나는 409(CLOSE_ALREADY_RUNNING 또는 CLOSE_NOT_STARTABLE), 마감 실행 1개·반영 중복 0")
    void concurrentStartsRunOnlyOnce() throws Exception {
        enterFlowTrades();
        closeIntake(D1);
        String request = closeRunJson(D1, EXECUTION, "FULL");

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Callable<MockHttpServletResponse> start = () -> {
            ready.countDown();
            go.await(10, TimeUnit.SECONDS);
            return postCloseRun(request).andReturn().getResponse();
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<MockHttpServletResponse> responses = new ArrayList<>();
        try {
            Future<MockHttpServletResponse> f1 = pool.submit(start);
            Future<MockHttpServletResponse> f2 = pool.submit(start);
            ready.await(10, TimeUnit.SECONDS);
            go.countDown();
            responses.add(f1.get(30, TimeUnit.SECONDS));
            responses.add(f2.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        List<MockHttpServletResponse> accepted = responses.stream().filter(r -> r.getStatus() == 202).toList();
        List<MockHttpServletResponse> rejected = responses.stream().filter(r -> r.getStatus() == 409).toList();
        assertThat(accepted).as("202 응답").hasSize(1);
        assertThat(rejected).as("409 응답").hasSize(1);
        String code = JsonPath.read(rejected.get(0).getContentAsString(), "$.code");
        assertThat(code).isIn(REJECT_CODES);

        long runId = ((Number) JsonPath.read(accepted.get(0).getContentAsString(), "$.closeRunId")).longValue();
        assertThat((String) awaitCloseRun(runId).read("$.status")).isEqualTo("COMPLETED");
        assertThat(count("SELECT COUNT(*) FROM close_execution WHERE biz_date = DATE '2026-01-02' AND basis = 'EXECUTION'"))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM trade_posting WHERE basis = 'EXECUTION'")).isEqualTo(5);
        assertThat(duplicateActivePostingKeys()).isZero();
        assertThat(positions(EXECUTION)).containsExactlyElementsOf(flowExecutionRows());
    }

    // B9: 실행 중이든 끝났든 두 번째 시작은 거부
    @Test
    @DisplayName("시작 직후 같은 요청을 다시 보내면 409(CLOSE_ALREADY_RUNNING 또는 CLOSE_NOT_STARTABLE)")
    void immediateSecondStartIsRejected() throws Exception {
        enterFlowTrades();
        closeIntake(D1);
        long runId = startCloseRun(closeRunJson(D1, EXECUTION, "FULL"));

        MockHttpServletResponse second = postCloseRun(closeRunJson(D1, EXECUTION, "FULL")).andReturn().getResponse();
        assertThat(second.getStatus()).isEqualTo(409);
        assertThat((String) JsonPath.read(second.getContentAsString(), "$.code")).isIn(REJECT_CODES);

        assertThat((String) awaitCloseRun(runId).read("$.status")).isEqualTo("COMPLETED");
        assertThat(count("SELECT COUNT(*) FROM close_execution")).isEqualTo(1);
        assertThat(duplicateActivePostingKeys()).isZero();
    }
}
