package dev.bondflow.app.calendar;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import dev.bondflow.app.config.BondFlowProperties;

/**
 * 앱 기동 시 설정 범위의 BUSINESS_DAY 행이 없으면 만든다. 이미 있는 행은 건드리지 않는다(마감 상태 보존).
 * 새 행은 입력 OPEN, 체결·결제 마감 NOT_STARTED.
 */
@Component
public class BusinessDayInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BusinessDayInitializer.class);

    private final JdbcTemplate jdbc;
    private final BondFlowProperties.Calendar config;

    public BusinessDayInitializer(JdbcTemplate jdbc, BondFlowProperties properties) {
        this.jdbc = jdbc;
        this.config = properties.calendar();
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        HolidayCalendar calendar = HolidayCalendar.load(config.holidays());
        List<Object[]> rows = new ArrayList<>();
        for (LocalDate d = config.from(); !d.isAfter(config.to()); d = d.plusDays(1)) {
            rows.add(new Object[] {Date.valueOf(d), calendar.isBusinessDay(d) ? "Y" : "N"});
        }
        int[] counts = jdbc.batchUpdate("""
                MERGE INTO business_day d
                USING (SELECT ? AS biz_date, ? AS is_business_day FROM dual) s
                ON (d.biz_date = s.biz_date)
                WHEN NOT MATCHED THEN INSERT
                    (biz_date, is_business_day, intake_status, execution_close_status, settlement_close_status, updated_at)
                VALUES (s.biz_date, s.is_business_day, 'OPEN', 'NOT_STARTED', 'NOT_STARTED',
                        CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS TIMESTAMP))""", rows);
        long inserted = java.util.Arrays.stream(counts).filter(c -> c > 0).count();
        log.info("business_day calendar {}~{}: {} days checked, {} inserted", config.from(), config.to(),
                rows.size(), inserted);
    }
}
