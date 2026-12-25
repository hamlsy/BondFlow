package dev.bondflow.app.close;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.batch.MyBatisCursorItemReader;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.ChunkListener;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.listener.StepListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.batch.autoconfigure.BatchTaskExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import dev.bondflow.app.config.CloseProperties;
import dev.bondflow.app.config.CloseProperties.PostingMode;

/**
 * 기준별 마감 Job(H1, A4). 단계: PRECHECK → POST_TRADES → POST_REDEMPTION → POST_CASHFLOWS → SNAPSHOT.
 * POST_REDEMPTION은 체결 기준의 만기 상환, POST_CASHFLOWS는 결제 기준의 이표와 만기 상환이다. 다른 기준에서는 아무것도 하지 않는다.
 * Job 파라미터: closeRunId(식별), portfolioIds(부분 재마감 대상, 쉼표 구분, 비식별).
 */
@Configuration(proxyBeanMethods = false)
public class CloseJobConfig {

    public static final String JOB_NAME = "closeJob";
    static final String SCOPE_KEY = "scopePortfolios";
    private static final String STEP_ID_KEY = "closeStepId";

    /** 마감 시작·재시작 API가 기다리지 않도록 Job을 별도 스레드에서 돌린다. */
    @Bean
    @BatchTaskExecutor
    TaskExecutor closeTaskExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("close-");
        executor.setConcurrencyLimit(4);
        return executor;
    }

    @Bean
    Job closeJob(JobRepository repository, Step precheckStep, Step postTradesStep, Step postRedemptionStep,
                 Step postCashflowsStep, Step snapshotStep, CloseDao dao, CloseFinalizer finalizer) {
        return new JobBuilder(JOB_NAME, repository)
                .start(precheckStep)
                .next(postTradesStep)
                .next(postRedemptionStep)
                .next(postCashflowsStep)
                .next(snapshotStep)
                .listener(new JobExecutionListener() {
                    @Override
                    public void beforeJob(JobExecution jobExecution) {
                        Long closeRunId = jobExecution.getJobParameters().getLong("closeRunId");
                        if (closeRunId != null) {
                            dao.setJobExecutionId(closeRunId, jobExecution.getId());
                        }
                    }

                    @Override
                    public void afterJob(JobExecution jobExecution) {
                        Long closeRunId = jobExecution.getJobParameters().getLong("closeRunId");
                        if (closeRunId == null) {
                            // 마감 API를 거치지 않고 실행된 Job(파라미터 없음). 기록할 마감 실행이 없다
                            return;
                        }
                        if (jobExecution.getStatus() == BatchStatus.COMPLETED) {
                            try {
                                finalizer.complete(closeRunId, scope(jobExecution));
                                return;
                            } catch (RuntimeException e) {
                                jobExecution.setStatus(BatchStatus.FAILED);
                                jobExecution.setExitStatus(ExitStatus.FAILED.addExitDescription(e));
                                finalizer.fail(closeRunId, "finalize failed: " + e);
                                return;
                            }
                        }
                        String reason = jobExecution.getAllFailureExceptions().stream()
                                .map(Throwable::toString).collect(Collectors.joining("; "));
                        finalizer.fail(closeRunId, reason.isEmpty() ? jobExecution.getStatus().name() : reason);
                    }
                })
                .build();
    }

    // ---- PRECHECK ----

    @Bean
    Step precheckStep(JobRepository repository, PlatformTransactionManager tx, CloseDao dao, PrecheckService precheck,
                      CloseStepRecorder recorder) {
        return new StepBuilder("PRECHECK", repository)
                .tasklet((contribution, chunkContext) -> {
                    StepExecution step = contribution.getStepExecution();
                    CloseRun run = run(step, dao);
                    // 재시작으로 다시 돌 때 이전 시도의 기록을 지운다
                    dao.jdbc().update("DELETE FROM precheck_error WHERE close_execution_id = ?", run.closeRunId());
                    dao.jdbc().update("DELETE FROM close_portfolio_result WHERE close_execution_id = ?",
                            run.closeRunId());
                    PrecheckService.Result result = precheck.run(run, partialPortfolios(step.getJobExecution()));
                    step.getJobExecution().getExecutionContext().putString(SCOPE_KEY,
                            result.scopePortfolios().stream().map(String::valueOf).collect(Collectors.joining(",")));
                    contribution.incrementWriteCount(result.checkedTrades());
                    return RepeatStatus.FINISHED;
                }, tx)
                .listener((StepExecutionListener) recorder.forStep("PRECHECK", null))
                .build();
    }

    // ---- POST_TRADES ----

    @Bean
    Step postTradesStep(JobRepository repository, PlatformTransactionManager tx, CloseProperties properties,
                        CloseDao dao, CloseMapper mapper, PortfolioPoster poster, CloseStepRecorder recorder,
                        MyBatisCursorItemReader<TradeToPost> postableReader,
                        ItemWriter<TradeToPost> postableWriter) {
        StepBuilder builder = new StepBuilder("POST_TRADES", repository);
        if (properties.postingMode() == PostingMode.NAIVE) {
            // baseline(A4): 전부 읽고 건별 반영, Step 끝에서 한 번 커밋
            return builder.tasklet((contribution, chunkContext) -> {
                StepExecution step = contribution.getStepExecution();
                CloseRun run = run(step, dao);
                List<TradeToPost> items = mapper.selectPostable(run.closeRunId(), run.bizDate(), run.basis().name(),
                        partialPortfolios(step.getJobExecution()));
                Set<Long> failed = dao.resultPortfolios(run.closeRunId());
                int posted = poster.postAll(items, run.basis(), run.closeRunId(), run.bizDate(), failed);
                contribution.incrementWriteCount(posted);
                return RepeatStatus.FINISHED;
            }, tx).listener((StepExecutionListener) recorder.forStep("POST_TRADES", null)).build();
        }
        CloseStepRecorder.Listener listener = recorder.forStep("POST_TRADES", null);
        return builder.<TradeToPost, TradeToPost>chunk(properties.chunkSize())
                .transactionManager(tx)
                .reader(postableReader)
                .writer(postableWriter)
                .listener((StepListener) listener)
                .build();
    }

    /** 반영 대상 커서. 대상 쿼리가 이미 반영된 거래를 빼므로 재시작 위치를 저장하지 않는다(saveState=false). */
    @Bean
    @StepScope
    MyBatisCursorItemReader<TradeToPost> postableReader(SqlSessionFactory sqlSessionFactory, CloseDao dao,
                                                        @Value("#{jobParameters['closeRunId']}") Long closeRunId,
                                                        @Value("#{jobParameters['portfolioIds']}") String portfolioIds) {
        CloseRun run = dao.findRun(closeRunId).orElseThrow();
        Map<String, Object> params = new HashMap<>();
        params.put("closeRunId", closeRunId);
        params.put("bizDate", run.bizDate());
        params.put("basis", run.basis().name());
        params.put("portfolioIds", parseIds(portfolioIds));
        MyBatisCursorItemReader<TradeToPost> reader = new MyBatisCursorItemReader<>();
        reader.setSqlSessionFactory(sqlSessionFactory);
        reader.setQueryId("dev.bondflow.app.close.CloseMapper.selectPostable");
        reader.setParameterValues(params);
        reader.setSaveState(false);
        return reader;
    }

    @Bean
    @StepScope
    ItemWriter<TradeToPost> postableWriter(PortfolioPoster poster, CloseDao dao,
                                           @Value("#{jobParameters['closeRunId']}") Long closeRunId) {
        CloseRun run = dao.findRun(closeRunId).orElseThrow();
        Set<Long> failed = dao.resultPortfolios(closeRunId);
        return chunk -> poster.postAll(chunk.getItems(), run.basis(), run.closeRunId(), run.bizDate(), failed);
    }

    // ---- 만기 상환과 이표 ----

    @Bean
    Step postRedemptionStep(JobRepository repository, PlatformTransactionManager tx, CloseDao dao,
                            CashflowService cashflows, CloseStepRecorder recorder) {
        return new StepBuilder("POST_REDEMPTION", repository)
                .tasklet(cashflowTasklet(Basis.EXECUTION, dao, cashflows), tx)
                .listener((StepExecutionListener) recorder.forStep("POST_REDEMPTION", Basis.EXECUTION))
                .build();
    }

    @Bean
    Step postCashflowsStep(JobRepository repository, PlatformTransactionManager tx, CloseDao dao,
                           CashflowService cashflows, CloseStepRecorder recorder) {
        return new StepBuilder("POST_CASHFLOWS", repository)
                .tasklet(cashflowTasklet(Basis.SETTLEMENT, dao, cashflows), tx)
                .listener((StepExecutionListener) recorder.forStep("POST_CASHFLOWS", Basis.SETTLEMENT))
                .build();
    }

    private static Tasklet cashflowTasklet(Basis onlyFor, CloseDao dao, CashflowService cashflows) {
        return (contribution, chunkContext) -> {
            StepExecution step = contribution.getStepExecution();
            CloseRun run = run(step, dao);
            if (run.basis() == onlyFor) {
                contribution.incrementWriteCount(cashflows.post(run, scope(step.getJobExecution())));
            }
            return RepeatStatus.FINISHED;
        };
    }

    // ---- SNAPSHOT ----

    @Bean
    Step snapshotStep(JobRepository repository, PlatformTransactionManager tx, CloseDao dao, SnapshotService snapshots,
                      CloseFinalizer finalizer, CloseStepRecorder recorder) {
        return new StepBuilder("SNAPSHOT", repository)
                .tasklet((contribution, chunkContext) -> {
                    StepExecution step = contribution.getStepExecution();
                    CloseRun run = run(step, dao);
                    Set<Long> completed = finalizer.completedPortfolios(run.closeRunId(), scope(step.getJobExecution()));
                    contribution.incrementWriteCount(snapshots.snapshot(run, completed));
                    return RepeatStatus.FINISHED;
                }, tx)
                .listener((StepExecutionListener) recorder.forStep("SNAPSHOT", null))
                .build();
    }

    // ---- 도우미 ----

    static CloseRun run(StepExecution step, CloseDao dao) {
        return dao.findRun(step.getJobExecution().getJobParameters().getLong("closeRunId")).orElseThrow();
    }

    static List<Long> scope(JobExecution job) {
        if (!job.getExecutionContext().containsKey(SCOPE_KEY)) {
            // PRECHECK 커밋과 Job 컨텍스트 저장 사이에 중단된 경우. 빈 대상으로 완료 처리하면 스냅샷이 비므로 실패시킨다
            throw new IllegalStateException("close scope is missing in the job execution context; roll back this close");
        }
        List<Long> ids = parseIds(job.getExecutionContext().getString(SCOPE_KEY));
        return ids == null ? List.of() : ids;
    }

    static List<Long> partialPortfolios(JobExecution job) {
        return parseIds(job.getJobParameters().getString("portfolioIds"));
    }

    static List<Long> parseIds(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return Arrays.stream(value.split(",")).map(String::strip).map(Long::valueOf).toList();
    }

    static String joinIds(Set<Long> ids) {
        return new LinkedHashSet<>(ids).stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** close_step 기록과 하트비트(B12). 하트비트는 REQUIRES_NEW로 따로 커밋한다. */
    @org.springframework.stereotype.Component
    public static class CloseStepRecorder {

        private final CloseDao dao;
        private final TransactionTemplate requiresNew;

        public CloseStepRecorder(CloseDao dao, PlatformTransactionManager tx) {
            this.dao = dao;
            this.requiresNew = new TransactionTemplate(tx);
            this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }

        /** onlyFor가 null이 아니면 그 기준의 마감에서만 close_step을 남긴다. */
        public Listener forStep(String stepName, Basis onlyFor) {
            return new Listener(stepName, onlyFor);
        }

        public class Listener implements StepExecutionListener, ChunkListener<TradeToPost, TradeToPost> {

            private final String stepName;
            private final Basis onlyFor;
            private final ThreadLocal<StepExecution> current = new ThreadLocal<>();

            Listener(String stepName, Basis onlyFor) {
                this.stepName = stepName;
                this.onlyFor = onlyFor;
            }

            @Override
            public void beforeStep(StepExecution stepExecution) {
                current.set(stepExecution);
                CloseRun run = run(stepExecution, dao);
                if (onlyFor != null && run.basis() != onlyFor) {
                    return;
                }
                Long id = requiresNew.execute(s -> dao.insertStep(run.closeRunId(), stepName));
                stepExecution.getExecutionContext().putLong(STEP_ID_KEY, id);
            }

            @Override
            public void afterChunk(Chunk<TradeToPost> chunk) {
                StepExecution step = current.get();
                if (step != null && step.getExecutionContext().containsKey(STEP_ID_KEY)) {
                    long id = step.getExecutionContext().getLong(STEP_ID_KEY);
                    requiresNew.executeWithoutResult(s -> dao.heartbeat(id, step.getWriteCount(),
                            "commit " + step.getCommitCount()));
                }
            }

            @Override
            public ExitStatus afterStep(StepExecution stepExecution) {
                current.remove();
                if (stepExecution.getExecutionContext().containsKey(STEP_ID_KEY)) {
                    long id = stepExecution.getExecutionContext().getLong(STEP_ID_KEY);
                    String status = stepExecution.getStatus() == BatchStatus.COMPLETED ? "COMPLETED" : "FAILED";
                    requiresNew.executeWithoutResult(s -> dao.finishStep(id, status, stepExecution.getWriteCount()));
                }
                return stepExecution.getExitStatus();
            }
        }
    }
}
