package dev.bondflow.app.trade;

/** 거래 등록 검증에 필요한 포트폴리오·채권 상태. 없으면 해당 값이 null. */
public record TradeRefData(String portfolioStatus, String bondStatus, Long faceUnit) {
}
