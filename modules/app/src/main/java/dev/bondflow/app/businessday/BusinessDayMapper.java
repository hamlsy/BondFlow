package dev.bondflow.app.businessday;

import java.time.LocalDate;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface BusinessDayMapper {

    BusinessDay findByDate(@Param("bizDate") LocalDate bizDate);

    /** 현재 업무일 = 영업일 중 체결 마감이 COMPLETED가 아닌 가장 이른 날. */
    LocalDate findCurrentBusinessDay();

    /** date 다음 영업일. 캘린더 범위를 넘으면 null. */
    LocalDate findNextBusinessDay(@Param("date") LocalDate date);

    /** OPEN → CLOSED. 바뀐 행 수(이미 CLOSED면 0). */
    int closeIntake(@Param("bizDate") LocalDate bizDate);

    /** CLOSED → OPEN, 체결 마감 NOT_STARTED일 때만. 바뀐 행 수. */
    int openIntake(@Param("bizDate") LocalDate bizDate);
}
