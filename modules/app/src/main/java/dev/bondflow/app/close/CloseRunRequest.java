package dev.bondflow.app.close;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import dev.bondflow.app.error.ApiException;
import dev.bondflow.app.error.ApiException.FieldError;

/** POST /api/close-runs 요청. */
public record CloseRunRequest(LocalDate bizDate, Basis basis, String scope, List<Long> portfolioIds, String reason) {

    public void validate() {
        List<FieldError> errors = new ArrayList<>();
        if (bizDate == null) {
            errors.add(new FieldError("bizDate", "required"));
        }
        if (basis == null) {
            errors.add(new FieldError("basis", "required, EXECUTION or SETTLEMENT"));
        }
        if (scope == null || !List.of("FULL", "PARTIAL").contains(scope)) {
            errors.add(new FieldError("scope", "required, FULL or PARTIAL"));
        }
        if ("PARTIAL".equals(scope)) {
            if (portfolioIds == null || portfolioIds.isEmpty()) {
                errors.add(new FieldError("portfolioIds", "required for PARTIAL"));
            } else if (portfolioIds.contains(null) || new HashSet<>(portfolioIds).size() != portfolioIds.size()) {
                errors.add(new FieldError("portfolioIds", "unique non-null ids"));
            }
        }
        if ("FULL".equals(scope) && portfolioIds != null) {
            errors.add(new FieldError("portfolioIds", "not allowed for FULL"));
        }
        if (reason != null && reason.length() > 500) {
            errors.add(new FieldError("reason", "at most 500 chars"));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }
}
