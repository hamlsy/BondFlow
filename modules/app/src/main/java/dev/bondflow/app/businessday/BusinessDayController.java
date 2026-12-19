package dev.bondflow.app.businessday;

import java.time.LocalDate;
import java.time.OffsetDateTime;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.bondflow.app.config.AppConfig;

@RestController
@RequestMapping("/api/business-days")
public class BusinessDayController {

    private final BusinessDayService service;

    public BusinessDayController(BusinessDayService service) {
        this.service = service;
    }

    @GetMapping("/{date}")
    public BusinessDayResponse get(@PathVariable LocalDate date) {
        return BusinessDayResponse.of(service.get(date));
    }

    @PostMapping("/{date}/intake:close")
    public BusinessDayResponse closeIntake(@PathVariable LocalDate date,
                                           @RequestBody(required = false) ReasonRequest body) {
        return BusinessDayResponse.of(service.closeIntake(date, body == null ? null : body.reason()));
    }

    @PostMapping("/{date}/intake:open")
    public BusinessDayResponse openIntake(@PathVariable LocalDate date,
                                          @RequestBody(required = false) ReasonRequest body) {
        return BusinessDayResponse.of(service.openIntake(date, body == null ? null : body.reason()));
    }

    public record ReasonRequest(String reason) {
    }

    public record BusinessDayResponse(LocalDate bizDate, boolean businessDay, String intakeStatus,
                                      String executionCloseStatus, String settlementCloseStatus,
                                      OffsetDateTime updatedAt) {

        public static BusinessDayResponse of(BusinessDay d) {
            return new BusinessDayResponse(d.bizDate(), d.businessDay(), d.intakeStatus(),
                    d.executionCloseStatus(), d.settlementCloseStatus(),
                    d.updatedAt().atZone(AppConfig.ZONE).toOffsetDateTime());
        }
    }
}
