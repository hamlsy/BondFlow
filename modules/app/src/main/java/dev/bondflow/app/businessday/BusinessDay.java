package dev.bondflow.app.businessday;

import java.time.LocalDate;
import java.time.LocalDateTime;

public record BusinessDay(
        LocalDate bizDate,
        String isBusinessDay,
        String intakeStatus,
        String executionCloseStatus,
        String settlementCloseStatus,
        LocalDateTime updatedAt) {

    public boolean businessDay() {
        return "Y".equals(isBusinessDay);
    }

    public boolean intakeOpen() {
        return "OPEN".equals(intakeStatus);
    }

    public boolean executionCloseNotStarted() {
        return "NOT_STARTED".equals(executionCloseStatus);
    }
}
