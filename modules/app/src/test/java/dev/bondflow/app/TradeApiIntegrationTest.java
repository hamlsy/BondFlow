package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

/**
 * 거래 API(등록·조회·취소). 계약 정본은 api/openapi.yaml.
 *
 * <p>기동 직후 현재 업무일은 2026-01-02(금). 다음 영업일은 2026-01-05(월).
 * 2026-02-13(금)의 다음 영업일은 설 연휴(2/16~18)를 건너뛴 2026-02-19(목).
 */
@DisplayName("거래 API")
class TradeApiIntegrationTest extends OracleIntegrationTestBase {

    static final String TODAY = "2026-01-02";
    static final String NEXT_BUSINESS_DAY = "2026-01-05";

    // ---------------- 도우미 ----------------

    static String tradeJson(String tradeRef, long portfolioId, long bondId, String side, String tradeDate,
                            String cycle, long quantity, String cleanPrice, String settlementDate) {
        String settlement = settlementDate == null ? "" : ",\n  \"settlementDate\": \"" + settlementDate + "\"";
        return """
                {
                  "tradeRef": "%s",
                  "portfolioId": %d,
                  "bondId": %d,
                  "side": "%s",
                  "tradeDate": "%s",
                  "settlementCycle": "%s",
                  "quantity": %d,
                  "cleanPrice": %s%s
                }
                """.formatted(tradeRef, portfolioId, bondId, side, tradeDate, cycle, quantity, cleanPrice, settlement);
    }

    /** 현재 업무일에 정상 매수 한 건 (포트폴리오 A, 채권 X, T1, 10,000,000) */
    static String validBuy(String tradeRef) {
        return tradeJson(tradeRef, PORTFOLIO_A, BOND_X, "BUY", TODAY, "T1", 10_000_000L, "10050.000", null);
    }

    ResultActions postTrade(String json) throws Exception {
        return mvc.perform(post("/api/trades").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    long createTrade(String json) throws Exception {
        MvcResult result = postTrade(json).andExpect(status().isCreated()).andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.tradeId")).longValue();
    }

    ResultActions cancel(long tradeId, String reason) throws Exception {
        var request = post("/api/trades/{tradeId}/cancel", tradeId);
        if (reason != null) {
            request.contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"" + reason + "\"}");
        }
        return mvc.perform(request);
    }

    static void expectProblem(ResultActions actions, int httpStatus, String code) throws Exception {
        actions.andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.status").value(httpStatus));
    }

    int tradeCount() {
        return count("SELECT COUNT(*) FROM trade_intake");
    }

    int auditCount() {
        return count("SELECT COUNT(*) FROM change_audit");
    }

    // ---------------- 등록 ----------------

    @Nested
    @DisplayName("거래 등록")
    class Create {

        @Test
        @DisplayName("현재 업무일 거래는 201·Location으로 등록되고 TRADE_INTAKE 1행(ACTIVE, 경과이자·결제금액 NULL)과 CREATE 감사 1행이 남는다")
        void createsTradeAndAudit() throws Exception {
            MvcResult result = postTrade(validBuy("TR-0001"))
                    .andExpect(status().isCreated())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.tradeId").value(notNullValue()))
                    .andExpect(jsonPath("$.tradeRef").value("TR-0001"))
                    .andExpect(jsonPath("$.portfolioId").value(PORTFOLIO_A))
                    .andExpect(jsonPath("$.bondId").value(BOND_X))
                    .andExpect(jsonPath("$.side").value("BUY"))
                    .andExpect(jsonPath("$.tradeDate").value(TODAY))
                    .andExpect(jsonPath("$.settlementCycle").value("T1"))
                    .andExpect(jsonPath("$.settlementDate").value(NEXT_BUSINESS_DAY))
                    .andExpect(jsonPath("$.quantity").value(10_000_000L))
                    .andExpect(jsonPath("$.cleanPrice").value(10050.0))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.createdBy").value(ACTOR))
                    .andExpect(jsonPath("$.createdAt").value(notNullValue()))
                    .andReturn();

            long tradeId = ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.tradeId")).longValue();
            assertThat(result.getResponse().getHeader("Location")).endsWith("/api/trades/" + tradeId);

            Map<String, Object> row = jdbc.queryForMap("SELECT * FROM trade_intake WHERE trade_id = ?", tradeId);
            assertThat(row.get("TRADE_REF")).isEqualTo("TR-0001");
            assertThat(row.get("STATUS")).isEqualTo("ACTIVE");
            assertThat(row.get("ACCRUED_INTEREST")).isNull();
            assertThat(row.get("SETTLEMENT_AMOUNT")).isNull();
            assertThat(row.get("CANCELLED_AT")).isNull();
            assertThat(row.get("CREATED_BY")).isEqualTo(ACTOR);
            assertThat(tradeCount()).isEqualTo(1);

            List<Map<String, Object>> audits = jdbc.queryForList("SELECT * FROM change_audit");
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).get("ENTITY_TYPE")).isEqualTo("TRADE_INTAKE");
            assertThat(audits.get(0).get("ENTITY_ID")).isEqualTo(String.valueOf(tradeId));
            assertThat(audits.get(0).get("ACTION")).isEqualTo("CREATE");
            assertThat(audits.get(0).get("ACTOR")).isEqualTo(ACTOR);
        }

        @Test
        @DisplayName("등록한 거래를 GET /api/trades/{tradeId}로 다시 읽을 수 있고, 없는 ID는 404 NOT_FOUND")
        void getTradeById() throws Exception {
            long tradeId = createTrade(validBuy("TR-0002"));

            mvc.perform(get("/api/trades/{tradeId}", tradeId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tradeId").value(tradeId))
                    .andExpect(jsonPath("$.tradeRef").value("TR-0002"));

            expectProblem(mvc.perform(get("/api/trades/{tradeId}", 987_654_321L)), 404, "NOT_FOUND");
        }

        // INV-09 (필수 테스트 7: T+0/T+1 결제일 계산)
        @Test
        @DisplayName("INV-09: T0 결제일은 체결일과 같다")
        void t0SettlesOnTradeDate() throws Exception {
            postTrade(tradeJson("TR-T0", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T0", 10_000_000L, "10050.000", null))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.settlementDate").value(TODAY));
        }

        // INV-09
        @Test
        @DisplayName("INV-09: T1 결제일은 다음 영업일이다 (2026-01-02 금 → 2026-01-05 월, 주말 건너뜀)")
        void t1SkipsWeekend() throws Exception {
            postTrade(tradeJson("TR-T1", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T1", 10_000_000L, "10050.000", null))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.settlementDate").value(NEXT_BUSINESS_DAY));
        }

        // INV-09
        @Test
        @DisplayName("INV-09: T1 결제일은 설 연휴를 건너뛴다 (2026-02-13 금 → 2026-02-19 목)")
        void t1SkipsLunarNewYearHolidays() throws Exception {
            moveCurrentBusinessDayTo("2026-02-13");

            postTrade(tradeJson("TR-SEOL", PORTFOLIO_A, BOND_X, "BUY", "2026-02-13", "T1", 10_000_000L, "10050.000", null))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.tradeDate").value("2026-02-13"))
                    .andExpect(jsonPath("$.settlementDate").value("2026-02-19"));
        }

        @Test
        @DisplayName("보낸 결제일이 계산값과 같으면 그대로 등록된다")
        void matchingSettlementDateIsAccepted() throws Exception {
            postTrade(tradeJson("TR-SD-OK", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T1", 10_000_000L, "10050.000",
                    NEXT_BUSINESS_DAY))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.settlementDate").value(NEXT_BUSINESS_DAY));
        }

        @Test
        @DisplayName("현재 업무일을 옮기면(2026-01-02~09 체결 마감 COMPLETED) 2026-01-12 거래가 등록된다")
        void currentBusinessDayMovesAfterCompletedCloses() throws Exception {
            moveCurrentBusinessDayTo("2026-01-12");

            postTrade(tradeJson("TR-0112", PORTFOLIO_A, BOND_X, "BUY", "2026-01-12", "T1", 10_000_000L, "10050.000", null))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.settlementDate").value("2026-01-13"));
        }

        // INV-09 (같은 trade_ref 재입력 거부)
        @Test
        @DisplayName("INV-09: 같은 trade_ref를 다시 보내면 409 DUPLICATE_TRADE_REF, 행·감사는 늘지 않는다")
        void duplicateTradeRefIsRejected() throws Exception {
            createTrade(validBuy("TR-DUP"));

            expectProblem(postTrade(tradeJson("TR-DUP", PORTFOLIO_B, BOND_Y, "BUY", TODAY, "T0", 20_000_000L,
                    "9990.000", null)), 409, "DUPLICATE_TRADE_REF");
            assertThat(tradeCount()).isEqualTo(1);
            assertThat(auditCount()).isEqualTo(1);
        }

        // I1
        @Test
        @DisplayName("현재 업무일이 아닌 영업일(미래 2026-01-05)은 409 NOT_CURRENT_BUSINESS_DAY")
        void futureBusinessDayIsRejected() throws Exception {
            expectProblem(postTrade(tradeJson("TR-FUT", PORTFOLIO_A, BOND_X, "BUY", NEXT_BUSINESS_DAY, "T0",
                    10_000_000L, "10050.000", null)), 409, "NOT_CURRENT_BUSINESS_DAY");
            assertThat(tradeCount()).isZero();
        }

        // I1
        @Test
        @DisplayName("체결 마감이 끝난 지난 영업일(현재 2026-01-12일 때 2026-01-09)은 409 NOT_CURRENT_BUSINESS_DAY")
        void pastCompletedDayIsRejected() throws Exception {
            moveCurrentBusinessDayTo("2026-01-12");

            expectProblem(postTrade(tradeJson("TR-PAST", PORTFOLIO_A, BOND_X, "BUY", "2026-01-09", "T0",
                    10_000_000L, "10050.000", null)), 409, "NOT_CURRENT_BUSINESS_DAY");
            assertThat(tradeCount()).isZero();
        }

        // B10
        @Test
        @DisplayName("비영업일(토요일 2026-01-03)은 409 NOT_BUSINESS_DAY")
        void nonBusinessDayIsRejected() throws Exception {
            expectProblem(postTrade(tradeJson("TR-SAT", PORTFOLIO_A, BOND_X, "BUY", "2026-01-03", "T0",
                    10_000_000L, "10050.000", null)), 409, "NOT_BUSINESS_DAY");
            assertThat(tradeCount()).isZero();
        }

        // INV-10 (필수 테스트 11)
        @Test
        @DisplayName("INV-10: 입력 마감 플래그가 CLOSED인 날은 409 INTAKE_CLOSED, 거래·감사가 늘지 않는다")
        void closedIntakeRejectsTrade() throws Exception {
            mvc.perform(post("/api/business-days/{date}/intake:close", TODAY)).andExpect(status().isOk());
            int auditsAfterClose = auditCount();

            expectProblem(postTrade(validBuy("TR-CLOSED")), 409, "INTAKE_CLOSED");
            assertThat(tradeCount()).isZero();
            assertThat(auditCount()).isEqualTo(auditsAfterClose);
        }

        // INV-10: 다시 열면 받는다
        @Test
        @DisplayName("INV-10: 입력 마감 플래그를 다시 열면 같은 거래가 등록된다")
        void reopenedIntakeAcceptsTrade() throws Exception {
            mvc.perform(post("/api/business-days/{date}/intake:close", TODAY)).andExpect(status().isOk());
            expectProblem(postTrade(validBuy("TR-REOPEN")), 409, "INTAKE_CLOSED");

            mvc.perform(post("/api/business-days/{date}/intake:open", TODAY)).andExpect(status().isOk());
            postTrade(validBuy("TR-REOPEN")).andExpect(status().isCreated());
        }

        // I1
        @Test
        @DisplayName("수량이 face_unit(10,000) 배수가 아니면 422 INVALID_QUANTITY")
        void quantityNotMultipleOfFaceUnitIsRejected() throws Exception {
            expectProblem(postTrade(tradeJson("TR-QTY", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T0",
                    10_005_000L, "10050.000", null)), 422, "INVALID_QUANTITY");
            assertThat(tradeCount()).isZero();
        }

        // B10
        @Test
        @DisplayName("보낸 결제일이 계산값과 다르면 422 SETTLEMENT_DATE_MISMATCH (T1인데 체결일을 보냄)")
        void settlementDateMismatchIsRejected() throws Exception {
            expectProblem(postTrade(tradeJson("TR-SDM", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T1",
                    10_000_000L, "10050.000", TODAY)), 422, "SETTLEMENT_DATE_MISMATCH");
            assertThat(tradeCount()).isZero();
        }

        @Test
        @DisplayName("없는 포트폴리오는 422 UNKNOWN_PORTFOLIO, 없는 채권은 422 UNKNOWN_BOND")
        void unknownReferencesAreRejected() throws Exception {
            expectProblem(postTrade(tradeJson("TR-UP", 987_654_321L, BOND_X, "BUY", TODAY, "T0",
                    10_000_000L, "10050.000", null)), 422, "UNKNOWN_PORTFOLIO");
            expectProblem(postTrade(tradeJson("TR-UB", PORTFOLIO_A, 987_654_321L, "BUY", TODAY, "T0",
                    10_000_000L, "10050.000", null)), 422, "UNKNOWN_BOND");
            assertThat(tradeCount()).isZero();
        }

        @Test
        @DisplayName("CLOSED 포트폴리오는 422 PORTFOLIO_NOT_ACTIVE, MATURED 채권은 422 BOND_NOT_ACTIVE")
        void inactiveReferencesAreRejected() throws Exception {
            expectProblem(postTrade(tradeJson("TR-PNA", PORTFOLIO_CLOSED, BOND_X, "BUY", TODAY, "T0",
                    10_000_000L, "10050.000", null)), 422, "PORTFOLIO_NOT_ACTIVE");
            expectProblem(postTrade(tradeJson("TR-BNA", PORTFOLIO_A, BOND_MATURED, "BUY", TODAY, "T0",
                    10_000_000L, "10050.000", null)), 422, "BOND_NOT_ACTIVE");
            assertThat(tradeCount()).isZero();
        }

        @Test
        @DisplayName("캘린더 범위 밖 체결일(2030-01-02, BUSINESS_DAY 행 없음)은 409 NOT_CURRENT_BUSINESS_DAY (404 아님)")
        void tradeDateOutsideCalendarIsNotCurrentBusinessDay() throws Exception {
            expectProblem(postTrade(tradeJson("TR-2030", PORTFOLIO_A, BOND_X, "BUY", "2030-01-02", "T0",
                    10_000_000L, "10050.000", null)), 409, "NOT_CURRENT_BUSINESS_DAY");
            assertThat(tradeCount()).isZero();
            assertThat(auditCount()).isZero();
        }

        @Test
        @DisplayName("정수 필드(quantity)에 소수를 보내면 잘라서 받지 않고 400 VALIDATION_FAILED")
        void fractionalQuantityIsValidationFailure() throws Exception {
            String json = """
                    {
                      "tradeRef": "TR-FRAC-Q",
                      "portfolioId": %d,
                      "bondId": %d,
                      "side": "BUY",
                      "tradeDate": "%s",
                      "settlementCycle": "T0",
                      "quantity": 10000000.5,
                      "cleanPrice": 10050.000
                    }
                    """.formatted(PORTFOLIO_A, BOND_X, TODAY);
            expectProblem(postTrade(json), 400, "VALIDATION_FAILED");
            assertThat(tradeCount()).isZero();
        }

        @Test
        @DisplayName("정수 필드(portfolioId)에 소수를 보내면 잘라서 받지 않고 400 VALIDATION_FAILED")
        void fractionalPortfolioIdIsValidationFailure() throws Exception {
            String json = """
                    {
                      "tradeRef": "TR-FRAC-P",
                      "portfolioId": %d.5,
                      "bondId": %d,
                      "side": "BUY",
                      "tradeDate": "%s",
                      "settlementCycle": "T0",
                      "quantity": 10000000,
                      "cleanPrice": 10050.000
                    }
                    """.formatted(PORTFOLIO_A, BOND_X, TODAY);
            expectProblem(postTrade(json), 400, "VALIDATION_FAILED");
            assertThat(tradeCount()).isZero();
        }

        @Test
        @DisplayName("등록 응답 createdAt과 감사 occurred_at은 서울 시각(+09:00, 지금 ±5분)이다")
        void createdAtIsSeoulTime() throws Exception {
            MvcResult result = postTrade(validBuy("TR-TIME")).andExpect(status().isCreated()).andReturn();

            assertSeoulNow((String) JsonPath.read(result.getResponse().getContentAsString(), "$.createdAt"));
            assertSeoulNow(latestAuditOccurredAt());
        }

        @Test
        @DisplayName("필수 필드(side)가 빠지면 400 VALIDATION_FAILED, errors에 필드 사유가 있다")
        void missingRequiredFieldIsValidationFailure() throws Exception {
            String json = """
                    {
                      "tradeRef": "TR-VAL",
                      "portfolioId": %d,
                      "bondId": %d,
                      "tradeDate": "%s",
                      "settlementCycle": "T0",
                      "quantity": 10000000,
                      "cleanPrice": 10050.000
                    }
                    """.formatted(PORTFOLIO_A, BOND_X, TODAY);
            ResultActions actions = postTrade(json);
            expectProblem(actions, 400, "VALIDATION_FAILED");
            actions.andExpect(jsonPath("$.errors[*].field").value(hasItem("side")));
            assertThat(tradeCount()).isZero();
        }

        @Test
        @DisplayName("trade_ref 패턴 위반(공백 포함)은 400 VALIDATION_FAILED")
        void invalidTradeRefPatternIsValidationFailure() throws Exception {
            expectProblem(postTrade(validBuy("TR 0001")), 400, "VALIDATION_FAILED");
            assertThat(tradeCount()).isZero();
        }

        @Test
        @DisplayName("날짜 형식 오류와 정의되지 않은 enum 값은 400 VALIDATION_FAILED")
        void malformedValuesAreValidationFailures() throws Exception {
            expectProblem(postTrade(tradeJson("TR-BADDATE", PORTFOLIO_A, BOND_X, "BUY", "2026-13-01", "T0",
                    10_000_000L, "10050.000", null)), 400, "VALIDATION_FAILED");
            expectProblem(postTrade(tradeJson("TR-BADCYC", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T2",
                    10_000_000L, "10050.000", null)), 400, "VALIDATION_FAILED");
            assertThat(tradeCount()).isZero();
        }
    }

    // ---------------- 검증 순서 ----------------

    @Nested
    @DisplayName("검증 순서 (400 → 422 존재·상태 → 409 날짜 → 422 수량 → 422 결제일 → 409 중복)")
    class ValidationOrder {

        @Test
        @DisplayName("없는 포트폴리오 + 비영업일이면 422 UNKNOWN_PORTFOLIO가 먼저")
        void referenceBeforeDate() throws Exception {
            expectProblem(postTrade(tradeJson("TR-O1", 987_654_321L, BOND_X, "BUY", "2026-01-03", "T0",
                    10_000_000L, "10050.000", null)), 422, "UNKNOWN_PORTFOLIO");
        }

        @Test
        @DisplayName("비영업일이면서 현재 업무일도 아니면 409 NOT_BUSINESS_DAY")
        void notBusinessDayBeforeNotCurrent() throws Exception {
            expectProblem(postTrade(tradeJson("TR-O2", PORTFOLIO_A, BOND_X, "BUY", "2026-01-04", "T0",
                    10_000_000L, "10050.000", null)), 409, "NOT_BUSINESS_DAY");
        }

        @Test
        @DisplayName("입력 마감 + 수량 오류면 409 INTAKE_CLOSED가 먼저")
        void dateRuleBeforeQuantity() throws Exception {
            setIntakeStatus(TODAY, "CLOSED");
            expectProblem(postTrade(tradeJson("TR-O3", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T0",
                    10_005_000L, "10050.000", null)), 409, "INTAKE_CLOSED");
        }

        @Test
        @DisplayName("수량 오류 + 결제일 불일치면 422 INVALID_QUANTITY가 먼저")
        void quantityBeforeSettlementDate() throws Exception {
            expectProblem(postTrade(tradeJson("TR-O4", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T1",
                    10_005_000L, "10050.000", TODAY)), 422, "INVALID_QUANTITY");
        }

        @Test
        @DisplayName("결제일 불일치 + trade_ref 중복이면 422 SETTLEMENT_DATE_MISMATCH가 먼저")
        void settlementDateBeforeDuplicate() throws Exception {
            createTrade(validBuy("TR-O5"));
            expectProblem(postTrade(tradeJson("TR-O5", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T1",
                    10_000_000L, "10050.000", TODAY)), 422, "SETTLEMENT_DATE_MISMATCH");
        }
    }

    // ---------------- 조회 ----------------

    @Nested
    @DisplayName("거래 조회")
    class ListTrades {

        /** 정렬 키와 다른 순서로 넣는다. 기대 순서: (A,X,R-002) (A,X,R-003) (A,Y,R-001) (B,X,R-004) (B,Y,R-005) */
        void insertShuffledTrades() throws Exception {
            createTrade(tradeJson("R-005", PORTFOLIO_B, BOND_Y, "BUY", TODAY, "T0", 10_000_000L, "10000.000", null));
            createTrade(tradeJson("R-003", PORTFOLIO_A, BOND_X, "SELL", TODAY, "T1", 10_000_000L, "10010.000", null));
            createTrade(tradeJson("R-001", PORTFOLIO_A, BOND_Y, "BUY", TODAY, "T1", 20_000_000L, "9990.000", null));
            createTrade(tradeJson("R-004", PORTFOLIO_B, BOND_X, "BUY", TODAY, "T0", 30_000_000L, "10020.000", null));
            createTrade(tradeJson("R-002", PORTFOLIO_A, BOND_X, "BUY", TODAY, "T0", 40_000_000L, "10030.000", null));
        }

        // B8 결정적 정렬
        @Test
        @DisplayName("결과는 입력 순서와 무관하게 (portfolio_id, bond_id, trade_date, trade_ref) 순이다")
        void sortedByDeterministicKey() throws Exception {
            insertShuffledTrades();

            mvc.perform(get("/api/trades").param("bizDate", TODAY))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(5))
                    .andExpect(jsonPath("$.page").value(0))
                    .andExpect(jsonPath("$.size").value(100))
                    .andExpect(jsonPath("$.items[0].tradeRef").value("R-002"))
                    .andExpect(jsonPath("$.items[1].tradeRef").value("R-003"))
                    .andExpect(jsonPath("$.items[2].tradeRef").value("R-001"))
                    .andExpect(jsonPath("$.items[3].tradeRef").value("R-004"))
                    .andExpect(jsonPath("$.items[4].tradeRef").value("R-005"));
        }

        @Test
        @DisplayName("page·size로 나눠 읽는다 (size=2, page=1 → 3·4번째, totalElements는 전체 5)")
        void paginates() throws Exception {
            insertShuffledTrades();

            mvc.perform(get("/api/trades").param("bizDate", TODAY).param("page", "1").param("size", "2"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.page").value(1))
                    .andExpect(jsonPath("$.size").value(2))
                    .andExpect(jsonPath("$.totalElements").value(5))
                    .andExpect(jsonPath("$.items.length()").value(2))
                    .andExpect(jsonPath("$.items[0].tradeRef").value("R-001"))
                    .andExpect(jsonPath("$.items[1].tradeRef").value("R-004"));
        }

        @Test
        @DisplayName("portfolioId·bondId·status·bizDate 필터가 적용된다")
        void filters() throws Exception {
            insertShuffledTrades();
            long cancelled = jdbc.queryForObject("SELECT trade_id FROM trade_intake WHERE trade_ref = 'R-003'", Long.class);
            cancel(cancelled, "입력 오류").andExpect(status().isOk());

            mvc.perform(get("/api/trades").param("portfolioId", String.valueOf(PORTFOLIO_A)))
                    .andExpect(jsonPath("$.totalElements").value(3))
                    .andExpect(jsonPath("$.items[0].tradeRef").value("R-002"))
                    .andExpect(jsonPath("$.items[1].tradeRef").value("R-003"))
                    .andExpect(jsonPath("$.items[2].tradeRef").value("R-001"));

            mvc.perform(get("/api/trades").param("portfolioId", String.valueOf(PORTFOLIO_A))
                            .param("bondId", String.valueOf(BOND_X)))
                    .andExpect(jsonPath("$.totalElements").value(2));

            mvc.perform(get("/api/trades").param("status", "CANCELLED"))
                    .andExpect(jsonPath("$.totalElements").value(1))
                    .andExpect(jsonPath("$.items[0].tradeRef").value("R-003"));

            mvc.perform(get("/api/trades").param("status", "ACTIVE"))
                    .andExpect(jsonPath("$.totalElements").value(4));

            mvc.perform(get("/api/trades").param("bizDate", NEXT_BUSINESS_DAY))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(0))
                    .andExpect(jsonPath("$.items.length()").value(0));
        }

        @Test
        @DisplayName("size가 범위(1~1000)를 벗어나면 400 VALIDATION_FAILED")
        void sizeOutOfRangeIsValidationFailure() throws Exception {
            expectProblem(mvc.perform(get("/api/trades").param("size", "0")), 400, "VALIDATION_FAILED");
            expectProblem(mvc.perform(get("/api/trades").param("size", "1001")), 400, "VALIDATION_FAILED");
        }
    }

    // ---------------- 취소 ----------------

    @Nested
    @DisplayName("거래 취소")
    class Cancel {

        // INV-09 (마감 전 취소 허용)
        @Test
        @DisplayName("INV-09: 체결 마감 NOT_STARTED·입력 OPEN이면 취소된다. 행은 남고 CANCELLED·cancelled_at, CANCEL 감사(사유 포함)")
        void cancelsBeforeClose() throws Exception {
            long tradeId = createTrade(validBuy("TR-C1"));

            cancel(tradeId, "입력 오류 정정")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tradeId").value(tradeId))
                    .andExpect(jsonPath("$.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.cancelledAt").value(notNullValue()));

            Map<String, Object> row = jdbc.queryForMap("SELECT * FROM trade_intake WHERE trade_id = ?", tradeId);
            assertThat(row.get("STATUS")).isEqualTo("CANCELLED");
            assertThat(row.get("CANCELLED_AT")).isNotNull();
            assertThat(tradeCount()).isEqualTo(1);

            List<Map<String, Object>> audits = jdbc.queryForList(
                    "SELECT * FROM change_audit WHERE action = 'CANCEL'");
            assertThat(audits).hasSize(1);
            assertThat(audits.get(0).get("ENTITY_TYPE")).isEqualTo("TRADE_INTAKE");
            assertThat(audits.get(0).get("ENTITY_ID")).isEqualTo(String.valueOf(tradeId));
            assertThat(audits.get(0).get("REASON")).isEqualTo("입력 오류 정정");
            assertThat(audits.get(0).get("ACTOR")).isEqualTo(ACTOR);
        }

        @Test
        @DisplayName("취소 응답 cancelledAt과 CANCEL 감사 occurred_at은 서울 시각(+09:00, 지금 ±5분)이다")
        void cancelledAtIsSeoulTime() throws Exception {
            long tradeId = createTrade(validBuy("TR-C-TIME"));

            MvcResult result = cancel(tradeId, "시각 확인").andExpect(status().isOk()).andReturn();

            assertSeoulNow((String) JsonPath.read(result.getResponse().getContentAsString(), "$.cancelledAt"));
            assertSeoulNow(latestAuditOccurredAt());
        }

        @Test
        @DisplayName("본문 없이도 취소된다 (보류 예외가 아니면 reason 선택)")
        void cancelsWithoutBody() throws Exception {
            long tradeId = createTrade(validBuy("TR-C2"));
            cancel(tradeId, null)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("CANCELLED"));
        }

        @Test
        @DisplayName("이미 취소된 거래를 다시 취소하면 409 TRADE_ALREADY_CANCELLED, 감사는 늘지 않는다")
        void cancelTwiceIsRejected() throws Exception {
            long tradeId = createTrade(validBuy("TR-C3"));
            cancel(tradeId, "1차").andExpect(status().isOk());
            int audits = auditCount();

            expectProblem(cancel(tradeId, "2차"), 409, "TRADE_ALREADY_CANCELLED");
            assertThat(auditCount()).isEqualTo(audits);
        }

        @Test
        @DisplayName("없는 거래 취소는 404 NOT_FOUND")
        void cancelUnknownTradeIs404() throws Exception {
            expectProblem(cancel(987_654_321L, "없음"), 404, "NOT_FOUND");
        }

        // INV-09 (마감 후 취소 거부: 409, 행 변화 없음, 감사에 거부 기록 없음) — B7, H4
        @Test
        @DisplayName("INV-09: 체결일의 체결 마감이 NOT_STARTED가 아니면(RUNNING·PARTIAL·COMPLETED·FAILED) 409 CANCEL_AFTER_CLOSE, 행·감사 변화 없음")
        void cancelAfterCloseIsRejected() throws Exception {
            long tradeId = createTrade(validBuy("TR-C4"));
            int audits = auditCount();

            for (String closeStatus : new String[] {"RUNNING", "PARTIAL", "COMPLETED", "FAILED"}) {
                setExecutionCloseStatus(TODAY, closeStatus);

                expectProblem(cancel(tradeId, "마감 후"), 409, "CANCEL_AFTER_CLOSE");

                Map<String, Object> row = jdbc.queryForMap("SELECT * FROM trade_intake WHERE trade_id = ?", tradeId);
                assertThat(row.get("STATUS")).as("close=%s", closeStatus).isEqualTo("ACTIVE");
                assertThat(row.get("CANCELLED_AT")).as("close=%s", closeStatus).isNull();
                assertThat(auditCount()).as("close=%s", closeStatus).isEqualTo(audits);
            }
        }

        // B7
        @Test
        @DisplayName("입력 마감 플래그가 CLOSED면 409 INTAKE_CLOSED, 행·감사 변화 없음")
        void cancelWithClosedIntakeIsRejected() throws Exception {
            long tradeId = createTrade(validBuy("TR-C5"));
            setIntakeStatus(TODAY, "CLOSED");
            int audits = auditCount();

            expectProblem(cancel(tradeId, "닫힌 뒤"), 409, "INTAKE_CLOSED");
            assertThat(jdbc.queryForObject("SELECT status FROM trade_intake WHERE trade_id = ?", String.class, tradeId))
                    .isEqualTo("ACTIVE");
            assertThat(auditCount()).isEqualTo(audits);
        }

        // B7: 롤백으로 NOT_STARTED가 된 날은 입력 마감을 다시 열면 취소할 수 있다
        @Test
        @DisplayName("입력 마감을 닫았다가 다시 열면 취소할 수 있다")
        void cancelAfterReopen() throws Exception {
            long tradeId = createTrade(validBuy("TR-C6"));
            mvc.perform(post("/api/business-days/{date}/intake:close", TODAY)).andExpect(status().isOk());
            expectProblem(cancel(tradeId, "닫힘"), 409, "INTAKE_CLOSED");

            mvc.perform(post("/api/business-days/{date}/intake:open", TODAY)).andExpect(status().isOk());
            cancel(tradeId, "다시 열림").andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("CANCELLED"));
        }

        @Test
        @DisplayName("취소한 거래의 trade_ref도 재사용할 수 없다 (uk_trade_ref, 새 trade_ref로 재입력)")
        void cancelledTradeRefCannotBeReused() throws Exception {
            long tradeId = createTrade(validBuy("TR-C7"));
            cancel(tradeId, "정정").andExpect(status().isOk());

            expectProblem(postTrade(validBuy("TR-C7")), 409, "DUPLICATE_TRADE_REF");
            postTrade(validBuy("TR-C7-R")).andExpect(status().isCreated())
                    .andExpect(header().string("Location", containsString("/api/trades/")));
        }
    }
}
