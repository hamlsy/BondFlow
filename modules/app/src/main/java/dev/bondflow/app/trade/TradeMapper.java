package dev.bondflow.app.trade;

import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TradeMapper {

    long nextTradeId();

    /** 포트폴리오 상태, 채권 상태, face_unit. 없는 쪽은 null. */
    TradeRefData findRefData(@Param("portfolioId") long portfolioId, @Param("bondId") long bondId);

    boolean existsByTradeRef(@Param("tradeRef") String tradeRef);

    void insert(Trade trade);

    Trade findById(@Param("tradeId") long tradeId);

    List<Trade> search(@Param("q") TradeQuery query);

    long count(@Param("q") TradeQuery query);

    /** ACTIVE → CANCELLED. 바뀐 행 수(이미 CANCELLED면 0). */
    int cancel(@Param("tradeId") long tradeId);

    record TradeQuery(LocalDate bizDate, Long portfolioId, Long bondId, String status, long offset, int size) {
    }
}
