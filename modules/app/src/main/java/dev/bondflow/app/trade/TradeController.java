package dev.bondflow.app.trade;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.bondflow.app.config.AppConfig;

@RestController
@RequestMapping("/api/trades")
public class TradeController {

    private final TradeService service;

    public TradeController(TradeService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<TradeResponse> create(@RequestBody TradeCreateRequest request) {
        Trade trade = service.create(request);
        return ResponseEntity.created(URI.create("/api/trades/" + trade.tradeId())).body(TradeResponse.of(trade));
    }

    @GetMapping
    public PageResponse list(@RequestParam(required = false) LocalDate bizDate,
                             @RequestParam(required = false) Long portfolioId,
                             @RequestParam(required = false) Long bondId,
                             @RequestParam(required = false) String status,
                             @RequestParam(defaultValue = "0") int page,
                             @RequestParam(defaultValue = "100") int size) {
        TradeService.Page result = service.list(bizDate, portfolioId, bondId, status, page, size);
        return new PageResponse(result.items().stream().map(TradeResponse::of).toList(),
                result.page(), result.size(), result.totalElements());
    }

    @GetMapping("/{tradeId}")
    public TradeResponse get(@PathVariable long tradeId) {
        return TradeResponse.of(service.get(tradeId));
    }

    @PostMapping("/{tradeId}/cancel")
    public TradeResponse cancel(@PathVariable long tradeId,
                                @RequestBody(required = false) CancelRequest body) {
        return TradeResponse.of(service.cancel(tradeId, body == null ? null : body.reason()));
    }

    public record CancelRequest(String reason) {
    }

    public record PageResponse(List<TradeResponse> items, int page, int size, long totalElements) {
    }

    public record TradeResponse(long tradeId, String tradeRef, long portfolioId, long bondId, String side,
                                LocalDate tradeDate, String settlementCycle, LocalDate settlementDate,
                                long quantity, BigDecimal cleanPrice, Long accruedInterest,
                                Long settlementAmount, String status, OffsetDateTime cancelledAt,
                                String createdBy, OffsetDateTime createdAt) {

        static TradeResponse of(Trade t) {
            return new TradeResponse(t.tradeId(), t.tradeRef(), t.portfolioId(), t.bondId(), t.side(),
                    t.tradeDate(), t.settlementCycle(), t.settlementDate(), t.quantity(), t.cleanPrice(),
                    t.accruedInterest(), t.settlementAmount(), t.status(), offset(t.cancelledAt()),
                    t.createdBy(), offset(t.createdAt()));
        }

        private static OffsetDateTime offset(LocalDateTime value) {
            return value == null ? null : value.atZone(AppConfig.ZONE).toOffsetDateTime();
        }
    }
}
