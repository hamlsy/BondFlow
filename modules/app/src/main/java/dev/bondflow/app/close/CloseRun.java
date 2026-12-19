package dev.bondflow.app.close;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** CLOSE_EXECUTION 한 행. */
public record CloseRun(
        long closeRunId,
        LocalDate bizDate,
        Basis basis,
        Long jobExecutionId,
        String scope,
        String status,
        String requestedBy,
        LocalDateTime startedAt,
        LocalDateTime endedAt,
        long processedCount,
        int heldPortfolioCount,
        String stateHash,
        String logicVersion,
        String failureReason) {
}
