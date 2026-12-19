package dev.bondflow.app.close;

import org.springframework.stereotype.Component;

/** 기본 구현: 아무것도 하지 않는다. 테스트가 @Primary 빈으로 바꾼다. */
@Component
public class NoopPostingFaultInjector implements PostingFaultInjector {

    @Override
    public void beforePost(String basis, long portfolioId, long tradeId) {
    }
}
