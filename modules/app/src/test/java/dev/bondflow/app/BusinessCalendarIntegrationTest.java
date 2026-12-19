package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationContext;

/**
 * 앱 기동 시 영업일 캘린더 초기화(H8, ADR-002)와 업무일 조회 API.
 * 영업일 판정: 토·일 또는 calendar/kr-holidays.csv에 있는 날짜면 비영업일.
 */
@DisplayName("영업일 캘린더 초기화")
class BusinessCalendarIntegrationTest extends OracleIntegrationTestBase {

    @Test
    @DisplayName("기동 후 2026-01-01~2027-12-31의 모든 날짜(730일)가 BUSINESS_DAY에 있다")
    void calendarCoversConfiguredRange() {
        int rows = count("""
                SELECT COUNT(*) FROM business_day
                 WHERE biz_date BETWEEN DATE '2026-01-01' AND DATE '2027-12-31'
                """);
        // 2026년 365일 + 2027년 365일
        assertThat(rows).isEqualTo(730);
    }

    @ParameterizedTest(name = "{0} → is_business_day={1} ({2})")
    @DisplayName("영업일 판정: 평일 Y, 주말·공휴일·대체공휴일 N")
    @CsvSource({
            "2026-01-01, N, 신정(목)",
            "2026-01-02, Y, 평일(금)",
            "2026-01-03, N, 토요일",
            "2026-01-04, N, 일요일",
            "2026-01-05, Y, 평일(월)",
            "2026-02-13, Y, 설 연휴 전 평일(금)",
            "2026-02-16, N, 설날 연휴(월)",
            "2026-02-17, N, 설날(화)",
            "2026-02-18, N, 설날 연휴(수)",
            "2026-02-19, Y, 설 연휴 다음 평일(목)",
            "2026-03-02, N, 대체공휴일(월)",
            "2027-12-27, N, 대체공휴일(월)"
    })
    void businessDayFlag(String date, String expected, String note) {
        assertThat(businessDayRow(date).get("IS_BUSINESS_DAY")).isEqualTo(expected);
    }

    @Test
    @DisplayName("업무일 조회 API: 2026-01-02는 영업일, 입력 OPEN, 두 마감 NOT_STARTED")
    void getBusinessDay() throws Exception {
        mvc.perform(get("/api/business-days/{date}", "2026-01-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bizDate").value("2026-01-02"))
                .andExpect(jsonPath("$.businessDay").value(true))
                .andExpect(jsonPath("$.intakeStatus").value("OPEN"))
                .andExpect(jsonPath("$.executionCloseStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.settlementCloseStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.updatedAt").exists());

        mvc.perform(get("/api/business-days/{date}", "2026-02-17"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.businessDay").value(false));
    }

    @Test
    @DisplayName("업무일 조회 API: 캘린더 범위 밖 날짜는 404 NOT_FOUND")
    void getUnknownBusinessDayIs404() throws Exception {
        mvc.perform(get("/api/business-days/{date}", "2030-01-02"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Autowired
    ApplicationContext context;

    @Test
    @DisplayName("재기동 안전성: 초기화기를 다시 실행해도 이미 COMPLETED·CLOSED로 바꾼 행과 행 수가 그대로다")
    void rerunningInitializerKeepsExistingRows() throws Exception {
        setIntakeStatus("2026-01-02", "CLOSED");
        setExecutionCloseStatus("2026-01-02", "COMPLETED");
        jdbc.update("UPDATE business_day SET settlement_close_status = 'COMPLETED' WHERE biz_date = DATE '2026-01-02'");
        setExecutionCloseStatus("2026-01-05", "COMPLETED");
        int rowsBefore = count("SELECT COUNT(*) FROM business_day");

        // 구현 클래스(dev.bondflow.app.calendar.BusinessDayInitializer)에 컴파일 의존하지 않도록 빈 이름으로 찾는다
        ApplicationRunner initializer = context.getBean("businessDayInitializer", ApplicationRunner.class);
        initializer.run(null);

        assertThat(count("SELECT COUNT(*) FROM business_day")).isEqualTo(rowsBefore);
        Map<String, Object> day1 = businessDayRow("2026-01-02");
        assertThat(day1.get("INTAKE_STATUS")).isEqualTo("CLOSED");
        assertThat(day1.get("EXECUTION_CLOSE_STATUS")).isEqualTo("COMPLETED");
        assertThat(day1.get("SETTLEMENT_CLOSE_STATUS")).isEqualTo("COMPLETED");
        assertThat(day1.get("IS_BUSINESS_DAY")).isEqualTo("Y");
        Map<String, Object> day2 = businessDayRow("2026-01-05");
        assertThat(day2.get("INTAKE_STATUS")).isEqualTo("OPEN");
        assertThat(day2.get("EXECUTION_CLOSE_STATUS")).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("새로 만든 행의 상태는 입력 OPEN, 체결·결제 마감 NOT_STARTED다")
    void newRowsStartOpenAndNotStarted() {
        // resetDatabase가 상태를 되돌리므로, 아무도 건드리지 않는 먼 날짜로 확인한다
        Map<String, Object> row = businessDayRow("2027-11-30");
        assertThat(row.get("INTAKE_STATUS")).isEqualTo("OPEN");
        assertThat(row.get("EXECUTION_CLOSE_STATUS")).isEqualTo("NOT_STARTED");
        assertThat(row.get("SETTLEMENT_CLOSE_STATUS")).isEqualTo("NOT_STARTED");
    }
}
