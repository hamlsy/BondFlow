package dev.bondflow.app.trade;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** TRADE_INTAKE 한 행. */
public record Trade(
        Long tradeId,
        String tradeRef,
        Long portfolioId,
        Long bondId,
        String side,
        LocalDate tradeDate,
        String settlementCycle,
        LocalDate settlementDate,
        Long quantity,
        BigDecimal cleanPrice,
        Long accruedInterest,
        Long settlementAmount,
        String status,
        LocalDateTime cancelledAt,
        String createdBy,
        LocalDateTime createdAt) {
}
