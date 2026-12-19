package dev.bondflow.app.businessday;

import java.time.LocalDate;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.bondflow.app.audit.AuditWriter;
import dev.bondflow.app.error.ApiException;

@Service
public class BusinessDayService {

    private final BusinessDayMapper mapper;
    private final AuditWriter audit;

    public BusinessDayService(BusinessDayMapper mapper, AuditWriter audit) {
        this.mapper = mapper;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public BusinessDay get(LocalDate bizDate) {
        BusinessDay day = mapper.findByDate(bizDate);
        if (day == null) {
            throw ApiException.notFound("business day not found: " + bizDate);
        }
        return day;
    }

    /** 행을 FOR UPDATE로 잠그고 읽는다(J6 잠금 순서: business_day → 거래). 없으면 null. 호출자 트랜잭션 안에서 쓴다. */
    @Transactional
    public BusinessDay lock(LocalDate bizDate) {
        return mapper.lockForUpdate(bizDate);
    }

    /** 없으면 null. */
    @Transactional(readOnly = true)
    public BusinessDay find(LocalDate bizDate) {
        return mapper.findByDate(bizDate);
    }

    @Transactional(readOnly = true)
    public LocalDate currentBusinessDay() {
        LocalDate current = mapper.findCurrentBusinessDay();
        if (current == null) {
            throw new IllegalStateException("no open business day in calendar");
        }
        return current;
    }

    /** T0이면 체결일, T1이면 다음 영업일. */
    @Transactional(readOnly = true)
    public LocalDate settlementDate(LocalDate tradeDate, String settlementCycle) {
        if ("T0".equals(settlementCycle)) {
            return tradeDate;
        }
        LocalDate next = mapper.findNextBusinessDay(tradeDate);
        if (next == null) {
            throw new IllegalStateException("calendar has no business day after " + tradeDate);
        }
        return next;
    }

    @Transactional
    public BusinessDay closeIntake(LocalDate bizDate, String reason) {
        requireBusinessDay(bizDate);
        if (mapper.closeIntake(bizDate) == 1) {
            audit.write("BUSINESS_DAY", bizDate.toString(), "INTAKE_CLOSE",
                    Map.of("intakeStatus", "OPEN"), Map.of("intakeStatus", "CLOSED"), reason);
        }
        return mapper.findByDate(bizDate);
    }

    @Transactional
    public BusinessDay openIntake(LocalDate bizDate, String reason) {
        BusinessDay day = requireBusinessDay(bizDate);
        if (day.intakeOpen()) {
            return day;
        }
        if (!day.executionCloseNotStarted()) {
            throw ApiException.conflict("CLOSE_IN_PROGRESS",
                    "execution close is " + day.executionCloseStatus() + " on " + bizDate);
        }
        if (mapper.openIntake(bizDate) == 1) {
            audit.write("BUSINESS_DAY", bizDate.toString(), "INTAKE_OPEN",
                    Map.of("intakeStatus", "CLOSED"), Map.of("intakeStatus", "OPEN"), reason);
            return mapper.findByDate(bizDate);
        }
        // 조회와 갱신 사이에 상태가 바뀌었다. 다시 읽어 판단한다.
        BusinessDay latest = mapper.findByDate(bizDate);
        if (latest.intakeOpen()) {
            return latest;
        }
        throw ApiException.conflict("CLOSE_IN_PROGRESS",
                "execution close is " + latest.executionCloseStatus() + " on " + bizDate);
    }

    private BusinessDay requireBusinessDay(LocalDate bizDate) {
        BusinessDay day = mapper.lockForUpdate(bizDate);
        if (day == null) {
            throw ApiException.notFound("business day not found: " + bizDate);
        }
        if (!day.businessDay()) {
            throw ApiException.conflict("NOT_BUSINESS_DAY", bizDate + " is not a business day");
        }
        return day;
    }
}
