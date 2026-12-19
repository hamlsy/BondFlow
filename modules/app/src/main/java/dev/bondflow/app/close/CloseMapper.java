package dev.bondflow.app.close;

import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CloseMapper {

    /**
     * 반영 대상: 그 기준의 ACTIVE 반영 행이 없는 ACTIVE 거래 중, 이 마감 실행에서 보류·실패되지 않은
     * 포트폴리오의 것. portfolioIds가 null이면 모든 포트폴리오. 정렬 (portfolio_id, bond_id, trade_date, trade_ref).
     * NAIVE 모드가 이 메서드로 전부 읽고, CHUNK 모드는 같은 문장(id: selectPostable)을 커서로 읽는다.
     */
    List<TradeToPost> selectPostable(@Param("closeRunId") long closeRunId,
                                     @Param("bizDate") LocalDate bizDate,
                                     @Param("basis") String basis,
                                     @Param("portfolioIds") List<Long> portfolioIds);
}
