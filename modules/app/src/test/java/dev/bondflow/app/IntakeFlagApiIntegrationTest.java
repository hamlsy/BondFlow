package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 입력 마감 플래그 API (ADR-002, I1). intake:close / intake:open.
 * 닫기·열기는 감사에 남기고, 이미 같은 상태면 바꾸지 않고 200(감사 없음).
 */
@DisplayName("입력 마감 플래그 API")
class IntakeFlagApiIntegrationTest extends OracleIntegrationTestBase {

    static final String TODAY = "2026-01-02";

    ResultActions close(String date) throws Exception {
        return mvc.perform(post("/api/business-days/{date}/intake:close", date));
    }

    ResultActions open(String date) throws Exception {
        return mvc.perform(post("/api/business-days/{date}/intake:open", date));
    }

    List<Map<String, Object>> businessDayAudits() {
        return jdbc.queryForList(
                "SELECT * FROM change_audit WHERE entity_type = 'BUSINESS_DAY' ORDER BY audit_id");
    }

    static void expectProblem(ResultActions actions, int httpStatus, String code) throws Exception {
        actions.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(code));
    }

    @Test
    @DisplayName("닫기: OPEN → CLOSED, 응답은 업무일 상태, INTAKE_CLOSE 감사 1행(entity_id 'YYYY-MM-DD')")
    void closeIntake() throws Exception {
        close(TODAY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bizDate").value(TODAY))
                .andExpect(jsonPath("$.intakeStatus").value("CLOSED"))
                .andExpect(jsonPath("$.executionCloseStatus").value("NOT_STARTED"));

        assertThat(businessDayRow(TODAY).get("INTAKE_STATUS")).isEqualTo("CLOSED");
        List<Map<String, Object>> audits = businessDayAudits();
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).get("ENTITY_ID")).isEqualTo(TODAY);
        assertThat(audits.get(0).get("ACTION")).isEqualTo("INTAKE_CLOSE");
        assertThat(audits.get(0).get("ACTOR")).isEqualTo(ACTOR);
    }

    @Test
    @DisplayName("닫기 후 응답 updatedAt과 INTAKE_CLOSE 감사 occurred_at은 서울 시각(+09:00, 지금 ±5분)이다")
    void closeTimestampsAreSeoulTime() throws Exception {
        String body = close(TODAY).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertSeoulNow((String) com.jayway.jsonpath.JsonPath.read(body, "$.updatedAt"));
        assertSeoulNow(latestAuditOccurredAt());
    }

    @Test
    @DisplayName("닫기 응답은 항상 최신 상태다: DB에서 이미 CLOSED로 바뀐 날을 닫아도 intakeStatus=CLOSED")
    void closeResponseReflectsLatestState() throws Exception {
        setIntakeStatus(TODAY, "CLOSED");

        close(TODAY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bizDate").value(TODAY))
                .andExpect(jsonPath("$.intakeStatus").value("CLOSED"));
        assertThat(businessDayAudits()).isEmpty();
    }

    @Test
    @DisplayName("닫기 사유를 보내면 감사 reason에 남는다")
    void closeIntakeWithReason() throws Exception {
        mvc.perform(post("/api/business-days/{date}/intake:close", TODAY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"당일 입력 종료\"}"))
                .andExpect(status().isOk());

        assertThat(businessDayAudits()).singleElement()
                .satisfies(a -> assertThat(a.get("REASON")).isEqualTo("당일 입력 종료"));
    }

    @Test
    @DisplayName("열기: CLOSED → OPEN, INTAKE_OPEN 감사가 닫기 뒤에 남는다")
    void openIntake() throws Exception {
        close(TODAY).andExpect(status().isOk());

        open(TODAY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intakeStatus").value("OPEN"));

        assertThat(businessDayRow(TODAY).get("INTAKE_STATUS")).isEqualTo("OPEN");
        assertThat(businessDayAudits()).extracting(a -> a.get("ACTION"))
                .containsExactly("INTAKE_CLOSE", "INTAKE_OPEN");
    }

    @Test
    @DisplayName("멱등: 이미 CLOSED면 다시 닫아도 200·CLOSED, 감사는 늘지 않는다")
    void closeIsIdempotent() throws Exception {
        close(TODAY).andExpect(status().isOk());
        close(TODAY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intakeStatus").value("CLOSED"));

        assertThat(businessDayAudits()).hasSize(1);
    }

    @Test
    @DisplayName("멱등: 이미 OPEN이면 열어도 200·OPEN, 감사를 남기지 않는다")
    void openIsIdempotent() throws Exception {
        open(TODAY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intakeStatus").value("OPEN"));

        assertThat(businessDayAudits()).isEmpty();
    }

    @Test
    @DisplayName("비영업일(2026-01-03 토, 2026-02-17 설날)은 닫기·열기 모두 409 NOT_BUSINESS_DAY, 상태·감사 변화 없음")
    void nonBusinessDayIsRejected() throws Exception {
        expectProblem(close("2026-01-03"), 409, "NOT_BUSINESS_DAY");
        expectProblem(close("2026-02-17"), 409, "NOT_BUSINESS_DAY");
        expectProblem(open("2026-01-03"), 409, "NOT_BUSINESS_DAY");

        assertThat(businessDayRow("2026-01-03").get("INTAKE_STATUS")).isEqualTo("OPEN");
        assertThat(businessDayRow("2026-02-17").get("INTAKE_STATUS")).isEqualTo("OPEN");
        assertThat(businessDayAudits()).isEmpty();
    }

    @Test
    @DisplayName("캘린더에 없는 날짜는 404 NOT_FOUND")
    void unknownDateIs404() throws Exception {
        expectProblem(close("2030-01-02"), 404, "NOT_FOUND");
        expectProblem(open("2030-01-02"), 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("체결 마감이 NOT_STARTED가 아니면(RUNNING·PARTIAL·COMPLETED·FAILED) 열기는 409 CLOSE_IN_PROGRESS, CLOSED 유지·감사 없음")
    void openDuringCloseIsRejected() throws Exception {
        setIntakeStatus(TODAY, "CLOSED");

        for (String closeStatus : new String[] {"RUNNING", "PARTIAL", "COMPLETED", "FAILED"}) {
            setExecutionCloseStatus(TODAY, closeStatus);

            expectProblem(open(TODAY), 409, "CLOSE_IN_PROGRESS");
            assertThat(businessDayRow(TODAY).get("INTAKE_STATUS")).as("close=%s", closeStatus).isEqualTo("CLOSED");
        }
        assertThat(businessDayAudits()).isEmpty();
    }
}
