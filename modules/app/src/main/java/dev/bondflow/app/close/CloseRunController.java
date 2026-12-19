package dev.bondflow.app.close;

import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.bondflow.app.businessday.BusinessDayController.BusinessDayResponse;
import dev.bondflow.app.businessday.BusinessDayController.ReasonRequest;
import dev.bondflow.app.config.AppConfig;

@RestController
@RequestMapping("/api/close-runs")
public class CloseRunController {

    private final CloseRunService service;
    private final CloseDao dao;

    public CloseRunController(CloseRunService service, CloseDao dao) {
        this.service = service;
        this.dao = dao;
    }

    @PostMapping
    public ResponseEntity<CloseRunResponse> start(@RequestBody CloseRunRequest request) {
        CloseRun run = service.start(request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).location(URI.create("/api/close-runs/" + run.closeRunId()))
                .body(CloseRunResponse.of(run));
    }

    @GetMapping
    public List<CloseRunResponse> list(@RequestParam(required = false) LocalDate bizDate,
                                       @RequestParam(required = false) Basis basis) {
        return service.list(bizDate, basis).stream().map(CloseRunResponse::of).toList();
    }

    @GetMapping("/{closeRunId}")
    public CloseRunResponse get(@PathVariable long closeRunId) {
        return CloseRunResponse.of(service.find(closeRunId));
    }

    @GetMapping("/{closeRunId}/steps")
    public List<StepResponse> steps(@PathVariable long closeRunId) {
        service.find(closeRunId);
        return dao.jdbc().query("SELECT step_name, partition_key, status, processed_count, last_commit_key, "
                + "last_heartbeat_at FROM close_step WHERE close_execution_id = ? ORDER BY close_step_id",
                (rs, i) -> new StepResponse(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getString(5), offset(CloseDao.toLocal(rs.getTimestamp(6)))),
                closeRunId);
    }

    @GetMapping("/{closeRunId}/portfolios")
    public List<PortfolioResultResponse> portfolios(@PathVariable long closeRunId) {
        service.find(closeRunId);
        return dao.jdbc().query("SELECT portfolio_id, status, hold_reason, precheck_error_count, processed_count, "
                + "state_hash, finished_at FROM close_portfolio_result WHERE close_execution_id = ? ORDER BY portfolio_id",
                (rs, i) -> new PortfolioResultResponse(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getLong(5), rs.getString(6), offset(CloseDao.toLocal(rs.getTimestamp(7)))),
                closeRunId);
    }

    @GetMapping("/{closeRunId}/precheck-errors")
    public List<PrecheckErrorResponse> precheckErrors(@PathVariable long closeRunId) {
        service.find(closeRunId);
        return dao.jdbc().query("SELECT portfolio_id, trade_id, rule_name, detail, detected_at FROM precheck_error "
                + "WHERE close_execution_id = ? ORDER BY portfolio_id, trade_id NULLS FIRST, precheck_error_id",
                (rs, i) -> new PrecheckErrorResponse(rs.getLong(1), (Long) rs.getObject(2, Long.class), rs.getString(3),
                        rs.getString(4), offset(CloseDao.toLocal(rs.getTimestamp(5)))),
                closeRunId);
    }

    @PostMapping("/{closeRunId}/restart")
    public ResponseEntity<CloseRunResponse> restart(@PathVariable long closeRunId,
                                                    @RequestBody(required = false) ReasonRequest body) {
        CloseRun run = service.restart(closeRunId, body == null ? null : body.reason());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(CloseRunResponse.of(run));
    }

    @PostMapping("/{closeRunId}/rollback")
    public BusinessDayResponse rollback(@PathVariable long closeRunId,
                                        @RequestBody(required = false) ReasonRequest body) {
        return BusinessDayResponse.of(service.rollback(closeRunId, body == null ? null : body.reason()));
    }

    static OffsetDateTime offset(LocalDateTime value) {
        return value == null ? null : value.atZone(AppConfig.ZONE).toOffsetDateTime();
    }

    public record CloseRunResponse(long closeRunId, LocalDate bizDate, Basis basis, String scope, String status,
                                   String requestedBy, OffsetDateTime startedAt, OffsetDateTime endedAt,
                                   long processedCount, int heldPortfolioCount, String stateHash,
                                   String logicVersion, String failureReason) {

        static CloseRunResponse of(CloseRun r) {
            return new CloseRunResponse(r.closeRunId(), r.bizDate(), r.basis(), r.scope(), r.status(),
                    r.requestedBy(), offset(r.startedAt()), offset(r.endedAt()), r.processedCount(),
                    r.heldPortfolioCount(), r.stateHash(), r.logicVersion(), r.failureReason());
        }
    }

    public record StepResponse(String stepName, String partitionKey, String status, long processedCount,
                               String lastCommitKey, OffsetDateTime lastHeartbeatAt) {
    }

    public record PortfolioResultResponse(long portfolioId, String status, String holdReason, int precheckErrorCount,
                                          long processedCount, String stateHash, OffsetDateTime finishedAt) {
    }

    public record PrecheckErrorResponse(long portfolioId, Long tradeId, String ruleName, String detail,
                                        OffsetDateTime detectedAt) {
    }
}
