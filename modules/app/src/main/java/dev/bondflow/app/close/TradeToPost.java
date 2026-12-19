package dev.bondflow.app.close;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 반영 대상 거래(결정적 정렬 순으로 읽는다). */
public record TradeToPost(
        long tradeId,
        String tradeRef,
        long portfolioId,
        long bondId,
        String side,
        LocalDate tradeDate,
        LocalDate settlementDate,
        long quantity,
        BigDecimal cleanPrice,
        long faceUnit) {
}
