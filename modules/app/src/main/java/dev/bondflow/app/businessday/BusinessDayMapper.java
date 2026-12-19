package dev.bondflow.app.businessday;

import java.time.LocalDate;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface BusinessDayMapper {

    BusinessDay findByDate(@Param("bizDate") LocalDate bizDate);

    /** 행 잠금(FOR UPDATE, 대기). 없으면 null. 거래 등록·취소·입력 플래그가 쓴다(J6 잠금 순서). */
    BusinessDay lockForUpdate(@Param("bizDate") LocalDate bizDate);

    /** 행 잠금(FOR UPDATE NOWAIT). 못 잠그면 CannotAcquireLockException. 마감 시작·재시작·롤백이 쓴다. */
    BusinessDay lockForUpdateNowait(@Param("bizDate") LocalDate bizDate);

    /** 현재 업무일 = 영업일 중 체결 마감이 COMPLETED가 아닌 가장 이른 날. */
    LocalDate findCurrentBusinessDay();

    /** date 다음 영업일. 캘린더 범위를 넘으면 null. */
    LocalDate findNextBusinessDay(@Param("date") LocalDate date);

    /** OPEN → CLOSED. 바뀐 행 수(이미 CLOSED면 0). */
    int closeIntake(@Param("bizDate") LocalDate bizDate);

    /** CLOSED → OPEN, 체결 마감 NOT_STARTED일 때만. 바뀐 행 수. */
    int openIntake(@Param("bizDate") LocalDate bizDate);
}
