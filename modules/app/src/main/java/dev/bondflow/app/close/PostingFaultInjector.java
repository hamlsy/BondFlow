package dev.bondflow.app.close;

/**
 * 테스트 전용 장애 주입 지점(J6). 기본 구현은 아무것도 하지 않는다.
 * 테스트는 이 빈을 바꿔 특정 포트폴리오의 반영 중 예외를 낸다.
 */
public interface PostingFaultInjector {

    /** 거래 한 건을 반영하기 직전에 부른다. 예외를 던지면 그 포트폴리오가 FAILED가 된다. */
    void beforePost(String basis, long portfolioId, long tradeId);

    /** 현금흐름(이표, 상환) 한 건을 반영하기 직전에 부른다. */
    default void beforeCashflow(String basis, long portfolioId, long bondId) {
    }
}
