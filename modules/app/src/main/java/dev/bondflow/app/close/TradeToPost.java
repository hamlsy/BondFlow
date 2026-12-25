package dev.bondflow.app.close;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 반영 대상 거래(결정적 정렬 순으로 읽는다). periodStart는 결제일이 속한 이자기간의 시작일(없으면 null). */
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
        long faceUnit,
        BigDecimal couponRate,
        LocalDate periodStart) {
}
