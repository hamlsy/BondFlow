# 0주차 설계 제안: 구현 전 결정 사항

- 상태: **결정 확정 (2026-12-17)**. Q1~Q8은 사용자 답으로 확정했다. 이 문서의 결정은 Notion 명세 "확정 결정 (2026-12-17)" 절과 같고, 데이터 사전 초안과 다르면 이 문서가 우선한다. DDL과 OpenAPI는 각 주차에 따로 승인받는다.
- 근거 문서: Notion "BondFlow | Claude 개발용 명세"(6주 핵심판 절 우선), "Claude 개발 환경·에이전트 운영 명세", Claude Doc "BondFlow 데이터 사전 초안"
- 이 문서는 명세의 "Claude 개발 착수 프롬프트"가 요구하는 4가지 제안((1) 데이터 사전과 enum, (2) Oracle 저장량과 이미지, (3) Gradle 구조, (4) 불변식 테스트)과, 분석에서 찾은 명세 충돌·공백의 결정안을 담는다.
- 표시: **[결정]** 합리적 기본값으로 정한 것. **[확정 Qn]** 사용자 답으로 정한 것.

---

## A. 명세 충돌의 결정

### A1. 에이전트와 도구 범위 [결정]

충돌: 핵심판은 "에이전트 3개(테스트, 리뷰, 문서)", 환경 명세는 에이전트 10개·플러그인 7개·디자인 스킬·playwright MCP를 설치 확인 항목으로 요구한다.

결정: 부모 명세의 "하위 페이지와 다르면 핵심판 절을 따른다"에 따라 핵심판 기간의 설치 확인 항목을 줄인다.

| 구분 | 핵심판에서 사용 | 핵심판 이후 |
| --- | --- | --- |
| MCP | notion, oracle-sqlcl(읽기 전용 계정) | playwright |
| 에이전트 | test-qa, reviewer, docs-writer | spec-guard, backend-dev, sql-tuner, data-chaos, frontend-dev, frontend-qa |
| 플러그인 | 필수 없음 (code-review는 Claude Code 내장 `/code-review` 사용) | frontend-design 등 |
| 디자인 스킬 | 없음 | impeccable, web-design-guidelines |

설치 확인 항목(핵심판): `claude mcp list`에서 notion, oracle-sqlcl Connected / oracle-sqlcl로 `SELECT banner_full FROM v$version` 성공 / `.claude/agents`에 3개 존재.

### A2. 롤백과 "삭제 금지" 원칙 [확정 Q1]

충돌: 반영 내역은 지우지 않는다(REVERSAL 처리)는 원칙과, 롤백 후 재마감 시 UK `(trade_id, basis, posting_kind)` 위반이 부딪친다.

결정: **반영 행에 상태를 두고, 유효 행에만 유일성을 건다.**

- TRADE_POSTING, CASHFLOW_POSTING에 `posting_status VARCHAR2(12)`(ACTIVE, ROLLED_BACK)와 `rolled_back_by`(롤백한 close_execution_id) 추가.
- UK 대신 함수 기반 유니크 인덱스:
  `CREATE UNIQUE INDEX ux_trade_posting_active ON trade_posting (CASE WHEN posting_status='ACTIVE' THEN trade_id END, CASE WHEN posting_status='ACTIVE' THEN basis END, CASE WHEN posting_status='ACTIVE' THEN posting_kind END);`
- 롤백 = 해당 마감 실행의 반영 행을 ROLLED_BACK으로 바꾸고, POSITION·BOND_HOLDING_SUMMARY를 전날 스냅샷 기준으로 복원하고, 그날 스냅샷 행을 지운다(스냅샷은 파생 데이터이므로 삭제 허용, CHANGE_AUDIT에 기록).
- 효과: 원본·반영 이력은 남고, 같은 거래가 유효 상태로 두 번 반영되는 것은 DB가 막는다. Oracle 함수 기반 인덱스로 구현한 조건부 유니크다.

검토한 대안: (B) 반영 행 물리 삭제 + 감사 — 삭제 금지 원칙에 예외가 생겨 제외. (C) 롤백을 REVERSAL 반영으로만 처리 — UK에 회차 컬럼이 필요하고 행이 계속 늘어나 제외.

롤백한 날은 close_status를 NOT_STARTED로 되돌린다. 그 날의 입력 마감 플래그(intake_status)는 CLOSED로 그대로 둔다. 정정이 필요하면 OPERATOR가 플래그를 다시 연다(감사 기록).

### A3. API 명세 부재 [결정]

충돌: "API+OpenAPI를 먼저 완성"이지만 API는 핵심판 밖인 프론트엔드 명세에 후보로만 있다.

결정: 핵심판에 필요한 최소 API만 `api/openapi.yaml`로 확정한다. 1주차에 거래 API, 2주차에 마감 API를 쓰고, 각각 승인 후 고정한다. 핵심판 API는 다음과 같다.

| 메서드 | 경로 | 용도 | 주차 |
| --- | --- | --- | --- |
| POST | /api/trades | 거래 등록 (trade_ref 중복 시 409) | 1 |
| GET | /api/trades | 조회 (업무일, 포트폴리오, 채권, 상태) | 1 |
| POST | /api/trades/{tradeId}/cancel | 취소 (상태 변경 + 감사) | 1 |
| POST | /api/business-days/{date}/intake:close, :open | 입력 마감 플래그 (ADR-002) | 1 |
| POST | /api/close-runs | 마감 시작 (bizDate, scope FULL/PARTIAL, PARTIAL이면 portfolioIds) | 2 |
| GET | /api/close-runs/{id}, /steps, /precheck-errors | 상태, 단계, 하트비트, 사전점검 오류 | 2 |
| POST | /api/close-runs/{id}/restart | 실패한 Step부터 재시작 | 2 |
| POST | /api/close-runs/{id}/rollback | 롤백 (사유 필수) | 2 |
| GET | /api/positions, /api/snapshots?date= | 잔고, 스냅샷 | 2 |
| GET | /api/reconciliation?bizDate= | 대사 결과 | 2 |

핵심판은 인증이 없다(Spring Security는 6단계). 입력자·실행자(`created_by`, `requested_by`, `actor`)는 설정 파일의 고정 계정 이름(OPERATOR)으로 채운다. 로컬 전용이며 공개 배포하지 않는다.

### A4. 마감 구현 방식과 baseline [결정]

충돌: ADR-001은 Spring Batch 청크 처리(Cursor reader, Batch writer)를 기본으로 하는데, 측정 프로토콜은 baseline을 "흔한 실무 구현(건별 MyBatis 루프, selectList 후 일괄 커밋)"으로 둔다.

결정: 마감 Job은 Spring Batch로 하나만 만들고, 반영 Step의 구현을 설정으로 바꿀 수 있게 한다.

- `close.posting.mode=NAIVE`: Tasklet Step. selectList로 전부 읽고 건별 UPDATE, Step 끝에서 한 번 커밋 (H3·S06·S07 baseline)
- `close.posting.mode=CHUNK`: MyBatisCursorItemReader + MyBatisBatchItemWriter, 청크 커밋 (개선안)
- `close.lock-order=INPUT|BOND_ID`: BOND_HOLDING_SUMMARY 갱신 순서 (H2·P03 실험)
- `close.grid-size=1|2|4`: 포트폴리오 파티셔닝 병렬도 (기본 1)

2주차 정합성 테스트는 두 모드 모두에서 같은 상태 해시가 나와야 통과로 본다. baseline 선택 근거는 ADR-004로 남긴다.

---

## B. 명세 공백의 결정

### B1. 금액, 수량, 반올림 [결정]

- 데이터 사전은 금액이 NUMBER(18,2), 프론트엔드 명세는 "금액은 원 단위 정수"다. **금액은 NUMBER(18,0) 원 단위로 저장하고, 원 미만은 절사(RoundingMode.DOWN)한다.** 저장값이 모두 정수이므로 "포지션 = 시작 잔고 + 반영 순변동" 대사가 오차 없이 성립한다.
- 중간 계산은 BigDecimal(MathContext 정밀도 34)로 하고, 저장 직전에 한 번만 절사한다.
- 수량은 액면금액(원) NUMBER(20,0). 단가는 face_unit(10,000) 기준 NUMBER(12,3)로, 초안 그대로 둔다.
- 단가 → 금액: `단가환산금액 = floor(quantity × clean_price / face_unit)`. 결제금액 = 단가환산금액 + 경과이자.

### B2. 원가법 [확정 Q2]

결정: **이동평균법.** 매수는 장부금액에 그대로 더한다. 매도 시 장부금액 감소분 = `floor(book_amount × 매도수량 / 보유수량)`이고, 전량 매도면 장부금액 전액이다. 매매손익 = 단가환산금액 − 장부금액 감소분.

FIFO는 매수 로트 테이블이 추가로 필요해 제외했다.

### B3. 일수 계산 관행 [확정 Q3]

결정: 핵심판은 **ACT_ACT_ICMA 한 가지만 구현**한다. `day_count_convention` 컬럼은 남기되 CHECK 제약으로 `ACT_ACT_ICMA`만 허용한다. ACT_365F 등은 백로그다.

- 경과이자 = floor(액면 × (표면금리 / 연 지급횟수) × (이자기간 시작일~결제일 실제 일수) / (이자기간 실제 일수))
- 이표 금액은 기간마다 일정하다: floor(액면 × 표면금리 / 연 지급횟수)
- 할인채는 경과이자가 0이다.
- docs/conventions/day-count.md에 산식과 예시를 고정하고, 공개 산식임을 출처와 함께 적는다.

### B4. 보유기간 이자 정의 [확정 Q4]

명세는 이 값을 핵심판 3주차 범위에 넣었지만 정의가 없다.

결정: 매도 시 `holding_interest = floor(매도수량 × 표면금리 × 보유일수 / 365)`. 보유일수 = (매도 결제일 − max(직전 이자지급일, 보유분 가중평균 취득 결제일)). POSITION에 `avg_acquired_date`를 두고 이동평균과 같은 방식으로 갱신한다. 원천징수(백로그 1순위)가 이 값을 그대로 쓴다.

### B5. 할인채 만기 상환 [결정]

- 할인채(ZERO)도 BOND_COUPON_SCHEDULE에 행 1개(coupon_seq=1, coupon_rate=0, 발행일~만기일, is_final=Y)를 둔다. CASHFLOW_POSTING의 FK가 항상 성립한다.
- REDEMPTION은 잔고를 0으로 만들어야 하므로, CASHFLOW_POSTING에 `basis`, `quantity_delta`, `book_amount_delta`, `realized_pnl`, `posting_status`를 추가한다.
- UK는 `(portfolio_id, bond_id, coupon_seq, event_type, basis)`이고, A2의 유효 행 조건부 유니크로 바꾼다.
- COUPON은 SETTLEMENT 기준으로만 계산한다. REDEMPTION은 두 기준 모두에 반영하고, BOND_HOLDING_SUMMARY도 함께 줄인다.
- 불변식 "포지션 = 시작 잔고 + 순변동"의 순변동에 CASHFLOW_POSTING 수량 변동을 포함한다.

### B6. 이표 기준 수량 [결정]

- 기준 수량 = **지급일 직전 영업일 마감 스냅샷의 SETTLEMENT 기준 수량.** 이표는 지급일 마감의 POST_CASHFLOWS Step에서 반영한다.
- 이것은 BondFlow의 프로젝트 규칙이며, 시장 관행을 주장하지 않는다. 규칙 문서에 그렇게 적는다.
- 이표 금액 = `floor(기준수량 × 기간 금리 / 연 지급횟수)` (ACT_ACT_ICMA).

### B7. 체결·결제 기준 반영 시점과 취소 [결정 + 확정 Q7]

- EXECUTION 기준은 trade_date 업무일의 마감에서, SETTLEMENT 기준은 settlement_date 업무일의 마감에서 반영한다. T+0이면 같은 마감에서 둘 다 반영한다.
- **마감 후 취소는 금지한다 (Q7).** 취소는 trade_date 업무일이 `intake_status=OPEN`이고 `close_status=NOT_STARTED`일 때만 받는다. 아니면 409로 거부한다(사유 코드 `ALREADY_CLOSED` 또는 `INTAKE_CLOSED`). 마감이 진행 중일 때 취소가 끼어드는 경합(H1)도 같은 규칙으로 막힌다.
- 따라서 핵심판에서 취소된 거래에는 반영 행이 존재하지 않는다. 취소 거래는 사전점검과 반영 대상에서 빠진다.
- T+1 거래도 trade_date 마감이 끝나면 결제일 전이라도 취소할 수 없다.
- 롤백으로 close_status가 NOT_STARTED로 돌아간 날은, OPERATOR가 입력 마감 플래그를 다시 열면 취소할 수 있다.
- 마감 후 정정은 백로그의 원장정정(O4, LEDGER_CORRECTION)이 맡는다. `posting_kind`의 REVERSAL 값은 그때 쓰려고 남겨두고, 핵심판에서는 NORMAL만 만든다.
- 필수 테스트 "기마감 후 취소 정책"은 거부 동작(409, 반영·잔고 변화 없음, 감사에 거부 기록 없음)으로 검증한다.

### B8. 결정적 정렬과 사전점검 [결정]

- 반영 순서는 `(portfolio_id, bond_id, trade_date, trade_ref)`로 한다. trade_id(채번 순서)는 쓰지 않는다. 입력 순서를 섞어도 결과가 같아야 한다는 테스트를 통과하기 위해서다.
- 사전점검 규칙은 초안의 4개다. SETTLEMENT_BEFORE_TRADE, PRICE_OUT_OF_RANGE(0 < 단가 ≤ face_unit × 2, 범위는 설정값), SELL_EXCEEDS_POSITION(위 정렬 순서대로 진행할 때 체결 기준 잔고가 음수가 되는 시점이 있으면), BOND_MATURED(trade_date ≥ 만기일).
- 오류가 하나라도 있는 포트폴리오는 HELD로 두고, 그 포트폴리오의 모든 반영을 건너뛴다.

### B9. 마감 순서와 동시 실행 [결정 + 확정 Q8]

- D일 마감은 직전 영업일이 COMPLETED일 때만 시작할 수 있다 (Q8). 첫 업무일은 예외다. 보류된 포트폴리오가 있으면 D일은 PARTIAL로 남고, 부분 재마감으로 COMPLETED가 되기 전까지 D+1 마감을 막는다.
- 같은 업무일 동시 실행 방지: 기본은 마감 시작 시 BUSINESS_DAY 행에 `SELECT ... FOR UPDATE NOWAIT`를 걸고 close_status를 RUNNING으로 바꾸는 것이다. 여기에 Spring Batch JobInstance 파라미터(bizDate, scope, attempt)를 더한다. 다른 방식은 S11에서 비교한다.
- BUSINESS_DAY.close_status에 `FAILED`를 추가한다. CLOSE_EXECUTION 상태와 맞추기 위해서다.
- 재시작과 재실행을 구분한다. 재시작은 같은 JobExecution을 이어서 실패한 Step부터 다시 돌리고, close_execution_id는 그대로다. 재실행은 롤백 후 새 마감 실행이다.

### B10. 거래 입력 규칙 (ADR-002) [결정]

- trade_date는 intake_status=OPEN인 영업일이어야 한다. 아니면 거부한다(409, 사유 코드 INTAKE_CLOSED / NOT_BUSINESS_DAY).
- settlement_date는 서버가 T+0/T+1(영업일 기준)로 계산한다. 입력값과 다르면 거부한다.
- 마감 시작은 해당일 intake_status가 CLOSED일 때만 허용한다. H1 재현용 baseline은 설정 `close.require-intake-closed=false`로 끈다.

### B11. 상태 해시 [결정]

- 정의: POSITION(또는 지정 업무일 스냅샷)의 행을 `(portfolio_id, bond_id, basis)` 순으로 읽어, `portfolio_id|bond_id|basis|quantity|book_amount|avg_acquired_date` 고정 형식 문자열을 SHA-256에 순서대로 넣는다. version과 updated_at은 제외한다.
- 계산은 Java에서 커서로 스트리밍한다. Oracle LISTAGG는 100만 행에서 길이 제한에 걸리므로 쓰지 않는다.
- 포트폴리오별 해시는 같은 방식으로 포트폴리오마다 만든다(CLOSE_PORTFOLIO_RESULT.state_hash).

### B12. 하트비트와 멈춤 의심 [결정]

- 하트비트는 ChunkListener/StepExecutionListener에서 별도 `TransactionTemplate(PROPAGATION_REQUIRES_NEW)`로 CLOSE_STEP을 갱신한다. 같은 빈 안에서의 @Transactional 자기 호출은 쓰지 않는다(P02 함정).
- 커넥션 풀 크기는 grid-size × 2 + 2 이상으로 둔다. 하트비트용 커넥션 몫이다.
- 멈춤 의심: last_heartbeat_at이 설정값(기본 30초)보다 오래되면 경고한다. 그때 해당 세션의 V$SESSION을 조회해, blocking_session이 있으면 "락 대기", 없으면 "멈춤 의심"으로 구분한다. 세션 식별은 `DBMS_APPLICATION_INFO.SET_MODULE('bondflow', 'close:{id}:{step}')`으로 한다.
- 로컬 전용 권한: 앱 계정에 V_$SESSION, V_$LOCK SELECT를 부여한다. 분석용 읽기 전용 계정 bond_ro는 별도로 둔다.

### B13. ID 발급 [결정]

- 테이블별 명명 SEQUENCE를 쓴다(기본 CACHE 20). S12에서 CACHE 값을 바꿔 비교하기 쉽고, `INSERT ... SELECT seq.NEXTVAL` 집합 처리(S06)에도 그대로 쓸 수 있다.

### B14. 시드 데이터와 감사 [결정]

- 합성 데이터 생성기는 API를 거치지 않고 JDBC 배치로 적재한다. 감사는 적재 1회당 1행(action=SEED, seed·건수·커밋 해시 기록)으로 남긴다.

---

## C. 기술 버전과 환경 (제안 (2))

| 항목 | 결정 | 확인 방법 |
| --- | --- | --- |
| Java | 21 (Gradle toolchain으로 고정. 이 PC의 기본 `java`는 25이므로 toolchain 필수) | `./gradlew -v` |
| Spring Boot | [확정 Q5] 4.x 최신 패치 (Spring Batch 6, MyBatis Spring Boot Starter 4.x) | 0주차 빌드에서 버전 조합 확인 후 `libs.versions.toml`에 고정 |
| DB 이미지 | [확정 Q6] `gvenzl/oracle-free` 태그 고정. Testcontainers `oracle-free` 모듈의 기본 이미지라 로컬과 CI가 같은 이미지를 쓴다 | `SELECT banner_full FROM v$version` 결과를 측정 기록에 남김 |
| DB 제한 | compose에서 `cpus: 2`, `mem_limit: 2g`. Free 자체 제한과 같다 | `docker stats` |
| 마이그레이션 | Flyway + `flyway-database-oracle`. 26ai가 지원되지 않으면 명세대로 대체 방법을 ADR로 남긴다 | 0주차에 빈 마이그레이션 1개 적용 |
| 테스트 DB | Testcontainers Oracle Free. 통합 테스트와 CI에서 사용 | CI 통과 |
| 명령 | Gradle 태스크가 원본이고 Makefile은 얇은 래퍼(`make seed SIZE=1m` → `./gradlew :tools:seed:run --args=...`). Windows에서는 gradlew를 직접 쓴다 | — |

### 저장량 예산 (추정, 3주차에 DBA_SEGMENTS로 실측)

가정: 거래 100만 건, 업무일 20일, 포트폴리오 100개, 채권 2,000개, 포트폴리오×채권 보유 조합 5만 개.

| 대상 | 행 수 (추정) | 테이블+인덱스 (추정) |
| --- | --- | --- |
| TRADE_INTAKE | 100만 | 약 0.35GB |
| TRADE_POSTING | 약 200만 (기준 2개) | 약 0.4GB |
| POSITION_DAY_SNAPSHOT | 10만/일 × 20일 = 200만 | 약 0.3GB |
| CHANGE_AUDIT | 시드 제외 시 소량 | 0.1GB 미만 |
| 기타 | — | 0.1GB 미만 |
| 합계 (개발 스키마 1개) | — | **약 1.2GB** |

실험 스키마를 따로 두면 약 2배인 2.5GB로, 12GB 한도 안에 든다. 수백만 건(백로그 6순위)은 스키마 하나만 유지해야 한다. 위 수치는 모두 NOT_MEASURED 추정이다.

---

## D. Gradle 최소 멀티모듈 구조 (제안 (3))

```
bondflow/
├─ settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml
├─ modules/
│  ├─ domain/      순수 Java 21. 산식(경과이자·환산·손익·이표·보유기간 이자), enum, 값 객체. Spring 의존 없음
│  └─ app/         Spring Boot. REST API, MyBatis 매퍼, Spring Batch 마감 Job, Flyway 실행
├─ db/migration/   Flyway SQL (app 모듈이 리소스로 포함)
├─ tests/sql/      대사 SQL (app 통합 테스트와 CI가 실행)
├─ api/openapi.yaml
├─ docs/{adr, conventions, experiments, runbook, postmortems, proposals}
├─ docker-compose.yml, Makefile, CLAUDE.md, .mcp.json
├─ tools/seed/     3주차에 추가 (Gradle 하위 프로젝트)
└─ tools/chaos/    6주차에 추가
```

- API와 Batch를 한 Spring Boot 앱에 둔다. 마감은 항상 사람이 API로 시작하므로, 같은 프로세스에서 JobLauncher를 호출하는 쪽이 단순하다.
- `apps/web`은 핵심판에서 만들지 않는다. 위치만 예약한다.
- domain을 분리하는 이유: 골든 테스트가 DB 없이 몇 초 안에 돈다. 산식 코드가 MyBatis나 Spring에 묶이지 않는다.

---

## E. 골든 데이터 기반 불변식 테스트 (제안 (4))

손계산 기대값은 docs/conventions/golden-cases.md에 계산 과정과 함께 적는다(이동평균, ACT_ACT_ICMA, 가중평균 취득일 기준). 테스트는 기대값을 먼저 커밋하고 구현은 그 뒤에 한다(test-qa 담당).

### 골든 케이스 (domain 모듈 단위 테스트)

| ID | 항목 | 케이스 | 주차 |
| --- | --- | --- | --- |
| G-AI-01~03 | 경과이자 | 이자기간 첫날 결제(0원), 기간 중간, 이자지급일 전날 | 1 |
| G-PX-01~03 | 단가↔금액 | 액면가 단가, 할증 단가, 절사가 일어나는 단가 | 1 |
| G-PNL-01~03 | 매매손익 | 단일 매수 후 전량 매도, 2회 매수 후 일부 매도(이동평균), 손실 매도 | 1 |
| G-CF-01~03 | 이표·만기 | 정기 이표 지급, 이표채 만기(마지막 이표 + 원금), 할인채 만기 | 3 |
| G-HI-01~02 | 보유기간 이자 | 이자기간 내 매수·매도, 이자지급일을 넘긴 보유 | 3 |

### 불변식·통합 테스트 (app 모듈, Testcontainers Oracle)

| ID | 불변식 | 근거 | 주차 |
| --- | --- | --- | --- |
| INV-01 | POSITION = 시작 잔고 + ACTIVE 반영(거래+현금흐름)의 순변동, 기준별 | 필수 테스트 1 | 1 |
| INV-02 | BOND_HOLDING_SUMMARY.total_quantity = 해당 채권 POSITION 합, 기준별 | ADR-003 대사 | 1 |
| INV-03 | 완료된 업무일 스냅샷 = 그날 마감 직후 POSITION | 필수 테스트 3 | 2 |
| INV-04 | 같은 업무일 재실행·재시작 후 중복 반영 0 (유효 행 조건부 유니크 위반 0) | 필수 테스트 4 | 2 |
| INV-05 | 롤백 후 상태 해시 = 마감 전 상태 해시 | 필수 테스트 4 | 2 |
| INV-06 | 포트폴리오 A가 HELD·FAILED여도 B의 반영·잔고·포트폴리오 해시가 A 없이 마감한 결과와 같음 | 필수 테스트 5 | 2 |
| INV-07 | 거래 입력 순서를 섞어도 상태 해시 동일 | 필수 테스트 6 | 2 |
| INV-08 | NAIVE 모드와 CHUNK 모드의 마감 후 상태 해시 동일 | A4 | 2 |
| INV-09 | 같은 trade_ref 재입력 거부, T+0/T+1 결제일 계산, 마감 전 취소 허용·마감 후 취소 거부(409, 반영·잔고 변화 없음) | 필수 테스트 7 | 1~2 |
| INV-10 | intake_status=CLOSED이면 거래 입력 거부 | 필수 테스트 11 | 1 |
| INV-11 | 부분 재마감 후 대사 통과, 보류 포트폴리오만 미마감 | O1 | 2 |
| INV-12 | 하트비트 정지 시 멈춤 의심 경고, 실제 락 대기(blocking_session 존재)와 구분 | 필수 테스트 8 | 4 |
| INV-13 | 청크 커밋 중 프로세스 강제 종료 후 재시작 시 커밋된 청크 재반영 0, 대사 통과 | 필수 테스트 10 | 6 |
| INV-14 | 이표일·만기일 반영이 골든 값과 일치하고 INV-01, INV-02 유지 | 필수 테스트 9 | 3 |
| INV-15 | 체결 마감 D 미완료 시 결제 마감 D 시작 거부. 결제 D가 NOT_STARTED가 아니면 체결 D 롤백 거부 | H2 | 2 |
| INV-16 | 같은 기준의 뒤 날이 NOT_STARTED가 아니면 롤백 409(LATER_DAY_CLOSED), 상태 변화 없음 | H3 | 2 |
| INV-17 | 어떤 마감 뒤에도 결제 기준·체결 기준 POSITION 수량 ≥ 0, 매도 가능 수량 초과 매도는 보류 | I2 | 2 |

대사 SQL(tests/sql)은 INV-01, INV-02, INV-03을 SQL로 표현한 것이다. 결과가 0행이면 통과로 본다.

---

## F. 사용자 결정 기록 (2026-12-17)

| ID | 질문 | 결정 |
| --- | --- | --- |
| Q1 | 롤백 방식 | 반영 행 ROLLED_BACK 상태 + ACTIVE 행 조건부 유니크(함수 기반 인덱스) |
| Q2 | 원가법 | 이동평균 |
| Q3 | 일수 계산 관행 | ACT_ACT_ICMA 하나만 구현 |
| Q4 | 보유기간 이자 정의 | 가중평균 취득일 기준 ACT/365 |
| Q5 | Spring Boot 버전 | 4.x |
| Q6 | Oracle 이미지 | gvenzl/oracle-free 태그 고정 |
| Q7 | 마감 후 취소 | **금지** (권장안 "다음 업무일 REVERSAL" 대신 선택). 마감 후 정정은 백로그 O4 |
| Q8 | 다음 업무일 마감 조건 | 직전 영업일 COMPLETED 필수 |

## H. 2차 결정 (2026-12-17)

명세 공백 12개에 대해 추가로 질문하고 받은 답이다. 앞 절과 다르면 **이 절이 우선한다.**

### H1. 체결 마감과 결제 마감 분리 (사용자 결정, 명세 변경)

- 마감은 **기준(basis)별로 따로 실행**한다. 하나의 Spring Batch Job을 `basis=EXECUTION|SETTLEMENT` 파라미터로 돌린다. 프론트엔드 명세의 "기준(체결일/결제일) 선택 후 시작"과 같은 모양이다.
- 명세 변경: 정본 명세 2주차는 "한 Job 안의 체결·결제 기준 반영 Step"이었다. 이것을 "기준별 마감 실행"으로 바꾼다.
- 상태 분리: BUSINESS_DAY의 `close_status`를 `execution_close_status`와 `settlement_close_status`로 나눈다(값: NOT_STARTED, RUNNING, PARTIAL, COMPLETED, FAILED). CLOSE_EXECUTION에는 `basis` 컬럼을 추가한다.
- 기준별 Step 구성:

  | 기준 | Step 순서 |
  | --- | --- |
  | EXECUTION | PRECHECK → POST_TRADES(체결일 = D) → POST_REDEMPTION(만기일 = D) → SNAPSHOT |
  | SETTLEMENT | PRECHECK → POST_TRADES(결제일 = D) → POST_CASHFLOWS(이표 + 만기 상환) → SNAPSHOT |

- 이표는 결제 마감에서만, 만기 상환은 각 기준 마감이 자기 기준 잔고를 0으로 만든다(사용자 결정).
- Q8(전일 COMPLETED 필수)은 기준별로 적용한다. 체결 D+1은 체결 D가, 결제 D+1은 결제 D가 COMPLETED여야 한다.
- 결제 마감의 PRECHECK: 그 거래의 체결 반영(ACTIVE)이 없으면 해당 포트폴리오를 보류한다(규칙 `EXECUTION_NOT_POSTED`). 결제 기준 가용수량 규칙(O3)은 백로그 그대로 둔다.
- 상태 해시와 INV-01~03 대사는 기준별로 계산한다.

### H2. 같은 날 체결 마감과 결제 마감의 순서 [확정 2026-12-17]

조사 결과 (공개 자료 기준):
- 국채전문유통시장(장내)은 KTS에서 체결하고, 결제는 익일결제(T+1)다. 결제일에 거래소가 체결 내역을 참가자별로 집중차감하고, 증권은 예탁결제원 계좌대체, 대금은 BOK-Wire로 결제한다.
- 장외 채권은 체결 뒤 예탁결제원 매매확인시스템에서 결제자료로 확정한 다음, 증권과 대금을 동시결제(DVP)한다. 일반 채권시장의 장외 거래는 당일결제(T+0)가 기본이다.
- 두 경로 모두 **체결 → 결제자료 확정(청산·매매확인) → 결제일 결제** 순서다. 결제는 확정된 체결 내역을 입력으로 쓴다.
- 회계 쪽에서 체결일 기준과 결제일 기준은 회사가 고르는 정책이다(IFRS 9, US GAAP). 처리 순서를 정해 주지는 않는다.

결정: **결제 마감 D는 체결 마감 D가 COMPLETED일 때만 시작한다.** 롤백은 그 반대 순서로 한다(결제 D 롤백 → 체결 D 롤백).
- 이유: D일에 결제되는 T+0 거래는 D일에 체결된다. 체결 마감 D가 먼저 끝나야 결제 마감 D의 입력(체결 확정 내역)이 완전해진다. T+1 거래는 체결 D−1이 이미 끝나 있으므로 이 규칙에 자동으로 맞는다.
- 한계: 증권사 내부 백오피스 배치의 순서를 규정한 공개 문서는 찾지 못했다. 위 결론은 시장 인프라의 처리 흐름(체결 → 확정 → 결제)에서 끌어낸 추론이다. 다른 문서에서도 추론이라고 밝힌다.
- 다루지 않는 것: 장내 국채의 지준일 전일 T+2 예외는 핵심판에서 모델링하지 않는다.

### H3. 롤백 단위 (사용자 결정)

- 롤백 단위는 **(업무일, 기준)** 하나다. 그날 그 기준의 모든 포트폴리오가 함께 롤백된다. 거래별, 포트폴리오별 롤백은 없다.
- [확정 2026-12-17] 같은 기준으로 그 뒤 날의 마감이 NOT_STARTED가 아니면(진행·보류·완료·실패) **409로 거부**한다(사유 코드 `LATER_DAY_CLOSED`). 그 뒤 날의 잔고가 이 날의 잔고 위에 쌓여 있기 때문이다. 연쇄 롤백은 없다. 여러 날을 되돌리려면 최근 날부터 하루씩 롤백한다.
- H2의 순서 규칙에 따라, 체결 D 롤백은 결제 D가 NOT_STARTED일 때만 할 수 있다.

### H4. 거래 입력

- 결제 주기: TRADE_INTAKE에 `settlement_cycle`(T0, T1)을 입력으로 받는다. 결제일은 서버가 영업일 기준으로 계산한다.
- 가격 입력: 단가(clean_price) 입력만 받는다. `yield_rate` 컬럼은 핵심판 DDL에서 뺀다. 수익률 → 단가 환산은 백로그다.
- 취소 규칙(B7)의 "close_status"는 "execution_close_status"로 읽는다. 결제 마감 전이라도 체결 마감이 끝났으면 취소할 수 없다.

### H5. O1 정정 예외 (사용자 결정)

- 체결 마감에서 HELD된 포트폴리오에 한해, 그날 거래의 **취소와 재입력(새 trade_ref)**을 허용한다. intake_status가 CLOSED여도 허용한다.
- 감사에 사유가 필수다(action CANCEL / CREATE, reason). 마감된(COMPLETED) 포트폴리오의 거래는 여전히 취소할 수 없다.
- 정정 뒤 `scope=PARTIAL`로 그 포트폴리오만 다시 마감한다.

### H6. 장부와 잔고

- 장부금액(book_amount)은 단가환산금액만 쓴다. 매수 시 지급한 경과이자는 넣지 않는다.
  - 매매손익 = 매도 단가환산금액 − 장부 감소분
  - 이자 쪽 손익은 보유기간 이자와 이표로 따로 보인다.
- 현금 잔고는 추적하지 않는다. 결제금액, 이표, 원금은 반영 행에만 기록한다. 현금 부족 검사도 하지 않는다.
- 시작 잔고는 0이다. 모든 잔고는 거래로 생긴다. 합성 데이터는 첫 업무일에 초기 매수 거래를 넣는다.

### H7. 장애 후 재시작 (사용자 결정)

- 앱이 기동할 때 STARTED·STOPPING 상태로 남은 JobExecution과 StepExecution(고아 실행)을 찾는다. 이들을 FAILED로 표시하고 종료 시각을 채운다. 같은 CLOSE_EXECUTION과 CLOSE_STEP도 FAILED로 바꾸고, 감사에 `ORPHAN_MARKED_FAILED`를 남긴다.
- 재시작은 OPERATOR가 restart API로 수동으로 한다. 자동 재시작은 하지 않는다(마감은 항상 수동 시작).
- 런북(docs/runbook)의 "서버 다운" 절차가 이 동작을 기준으로 쓰인다.

### H8. 영업일 캘린더 (사용자 결정)

- 실제 한국 공휴일을 쓴다. 관공서의 공휴일에 관한 규정 기준이며 대체공휴일을 포함한다. 연도별 정적 CSV(`db/seed/holidays/YYYY.csv`)를 저장소에 두고 시드로 BUSINESS_DAY에 적재한다. → J1로 변경: classpath CSV 하나를 앱 기동 시 적재.
- 시장 연말 휴장일(12/31)은 넣지 않는다. 외부 API는 쓰지 않는다.
- CSV에는 출처와 확인 날짜를 주석으로 남긴다. 범위는 합성 데이터 기간과 채권 만기를 덮는 연도까지다.
- 이자지급일·만기일이 비영업일이면 지급만 **다음 영업일**로 미룬다. 이자기간과 이표 금액 계산은 원래(미조정) 날짜 기준이다. BOND_COUPON_SCHEDULE은 period_start·period_end를 미조정 날짜로 두고, payment_date만 조정된 날짜로 둔다.

### H9. 합성 데이터 프리셋

| 항목 | 값 |
| --- | --- |
| 건수의 뜻 | 거래(TRADE_INTAKE) 수. 10만, 100만 |
| 규모 | 포트폴리오 100, 채권 2,000, 업무일 20 |
| 편중 | 채권과 포트폴리오에 Zipf(s=1.1). 업무일 1개에 거래 30% 집중(R1 "거래가 몰린 날") |
| 재현성 | seed=42 기본. 실행마다 seed, 건수, 분포 파라미터를 측정 기록에 남긴다 |
| 결제 주기 비율 | 별도 결정 전까지 T0 50%, T1 50% (설정값) |

## I. 3차 결정 (2026-12-17)

앞 절과 다르면 **이 절이 우선한다.**

### I1. 거래 입력 날짜와 입력 마감

- 거래의 trade_date는 **현재 업무일**만 허용한다. 현재 업무일 = execution_close_status가 COMPLETED가 아닌 가장 이른 영업일이다. 다른 날짜는 409(`NOT_CURRENT_BUSINESS_DAY`)로 거부한다.
- 입력 마감 플래그는 OPERATOR가 `intake:close` API로 직접 닫는다. 닫히지 않았으면 체결 마감 시작을 거부한다(`INTAKE_OPEN`).
  - H1 baseline은 설정 `close.require-intake-closed=false`로 이 검사를 끈다.
  - 닫기와 열기는 모두 감사에 남긴다.
- 수량은 0보다 크고, 채권의 face_unit 배수여야 한다(`INVALID_QUANTITY`).

### I2. 매도 가능 수량 = 매도 결제일의 예상 결제 기준 잔고 (사용자 결정, 범위 변경)

- 매도 점검은 체결 기준 잔고가 아니라 **결제 기준 잔고**로 한다. 기준 수량은 "이미 결제된 수량"이 아니라, 매도 결제일 시점에 **예상되는 결제 기준 잔고**다.
- 규칙 `SELL_EXCEEDS_AVAILABLE`가 초안의 `SELL_EXCEEDS_POSITION`을 대신한다. 체결 마감 PRECHECK에서 결정적 정렬 순서대로 점검한다.
  - 예상 결제잔고(t) = 결제 기준 POSITION + Σ(결제 미반영 ACTIVE 매수 중 결제일 ≤ t) − Σ(결제 미반영 ACTIVE 매도 중 결제일 ≤ t, 정렬상 앞선 매도와 이번 매도 포함)
  - 매도 결제일 이후의 모든 미결제 결제일 t에서(핵심판은 T0/T1뿐이라 D, D+1) 예상 결제잔고(t) ≥ 0이어야 통과한다.
- 효과:
  - 결제 기준 잔고는 어느 시점에도 음수가 되지 않는다. 그래서 결제 마감용 음수 규칙은 두지 않는다.
  - 체결 기준 잔고도 마지막 결제일의 예상값과 같으므로 음수가 되지 않는다.
  - "어제 T+1로 산 채권(오늘 결제)을 오늘 T+0으로 판다"는 통과한다. O3 현업 문제("환수 예정 채권의 당일 매도가 막힘")를 BondFlow가 해결하는 사례가 된다.
- **범위 변경:** 운영 시나리오 O3(결제 기준 가용수량 규칙)를 백로그 1순위에서 **핵심판 2주차**로 옮긴다. 백로그 1순위에는 원천징수와 세금만 남는다. 규칙 문서는 docs/conventions/available-quantity.md에 쓴다.
- 테스트 추가: G-AV-01~03(T+1 매수 후 당일 T+0 매도 허용, 결제 전 이중 매도 차단, T+1 매도 후 T+0 매수로 메꾸는 경우)과 INV-17.

### I3. 개발·측정 환경

- **금지어 목록:** 저장소 밖의 로컬 비공개 파일(`~/.bondflow/denylist.txt`)에 둔다. pre-commit hook이 이 파일을 읽어 검사하고, 파일이 없으면 커밋을 막는다. CI는 GitHub Secret으로 같은 목록을 받아 검사한다. 저장소에는 형식 예시(`docs/conventions/denylist.example.txt`, 실제 단어 없음)만 둔다.
- **측정 실행:** 측정할 때는 앱도 컨테이너로 돌린다(2 CPU, `-Xmx1g -Xms1g`, GC 로그 `-Xlog:gc*`). 개발은 호스트에서 한다. 실행마다 JVM 옵션, 이미지 태그, 커밋 해시를 측정 기록에 남긴다.
- **청크 크기:** 기본 1,000건이다. MyBatis 커서 fetchSize도 1,000으로 시작한다. 값을 바꾸는 것은 S07·P07 실험에서만 한다.

## J. 4차 결정 (2026-12-19)

1주차 리뷰 뒤에 받은 결정이다. 앞 절과 다르면 **이 절이 우선한다.**

### J1. 공휴일 CSV 적재 방식 (H8 변경, 사용자 결정)

- 공휴일은 classpath CSV 하나(`modules/app/src/main/resources/calendar/kr-holidays.csv`, 형식 `date,name`)에 둔다. 연도별 시드 파일(`db/seed/holidays/YYYY.csv`)은 만들지 않는다.
- 앱이 기동할 때 설정 범위(`bondflow.calendar.from`~`to`)의 BUSINESS_DAY 행 중 없는 행만 만든다. 이미 있는 행은 마감 상태를 포함해 바꾸지 않는다.
- CSV를 고쳐도 이미 만든 행의 영업일 여부는 바뀌지 않는다. 바꾸려면 데이터를 지우고 다시 기동한다(로컬 전용).
- 범위는 2026-01-01~2027-12-31이다. 3주차 합성 채권 만기가 이를 넘으면 범위와 CSV를 함께 늘린다.
- H8의 나머지(실제 한국 공휴일, 12/31 제외, 지급일만 다음 영업일 조정)는 그대로다.

### J2. 확인하지 못한 공휴일 (사용자 결정)

- 2027-05-03(노동절 대체공휴일), 2026-07-17·2027-07-17(제헌절), 2027-07-19(제헌절 대체공휴일)는 근거를 확인하지 못했다. CSV에 넣어 두고 머리말에 "확인 필요"로 표시한다.
- 2026-05-01 노동절은 KASI 2026 페이지에 없지만, 2026-04 공휴일법 개정 보도를 근거로 넣었다.
- 2주차 테스트는 2026년 1~2월 날짜만 쓰므로 이 날짜들의 영향을 받지 않는다. 확인되면 CSV를 고친다.

### J3. 마감 API 승인 (사용자 결정)

- `api/openapi.yaml` 0.2.0의 마감 API를 승인한다: /api/close-runs(시작·목록·조회·steps·portfolios·precheck-errors·restart·rollback), /api/positions, /api/snapshots, /api/reconciliation.
- 마감 시작과 재시작은 202로 응답하고 비동기로 돈다. 진행은 GET으로 본다.

### J4. 가중평균 취득일 (사용자 결정)

- 기준일은 체결 기준이면 체결일, 결제 기준이면 결제일이다.
- 수량 0에서 매수하면 avg_acquired_date = 기준일.
- 보유 중 추가 매수: 새 날짜 = 기존 날짜 + floor((기준일 − 기존 날짜)의 일수 × 매수 수량 / 매수 후 수량)일.
- 매도는 날짜를 바꾸지 않는다. 매도 뒤 수량이 0이면 NULL.
- 계산은 domain 모듈(순수 Java)에 두고 골든 테스트를 먼저 쓴다.

### J5. 이자 컬럼 채우는 시점 (사용자 결정)

- position_day_snapshot.accrued_interest는 2주차에 채운다. 스냅샷 업무일 D의 보유 수량으로 ACT_ACT_ICMA 경과이자를 계산한다.
  이자기간은 period_start ≤ D < period_end인 행이다. 할인채이거나 해당 행이 없으면 0이다.
- trade_posting.holding_interest(보유기간 이자, Q4)는 3주차에 골든 테스트를 먼저 쓰고 채운다. 그 전까지 NULL이다.

### J6. 2주차 마감 구현 계약 (메인 세션 결정, 명세 범위 안)

- **잠금 순서(직접 작성):** 거래 등록·취소는 business_day 행을 `FOR UPDATE`로 잠근 뒤 상태를 확인하고 거래를 쓴다.
  마감 시작과 롤백은 business_day 행을 `FOR UPDATE NOWAIT`로 잠그고, 못 잠그면 409 CLOSE_ALREADY_RUNNING이다.
  마감 시작은 직전 영업일 행도 함께(직전 영업일 → 당일 순) 잠근다. 직전 영업일의 롤백과 동시에 통과하지 못하게 하기 위해서다(2주차 리뷰 반영).
  재시작은 잠근 뒤 상태를 다시 읽고, 업무일 상태가 FAILED이고 그날 그 기준의 최신 마감 실행일 때만 허용한다. 아니면 409 CLOSE_NOT_FAILED다.
  같은 행을 잠그므로 입력 마감 경합(1주차 리뷰 지적 1)이 사라진다.
- **포트폴리오 격리:** 반영은 포트폴리오 단위로 한다(portfolio_id 순). 한 포트폴리오의 예외는 그 포트폴리오만 FAILED로 만들고 나머지는 계속한다.
  CHUNK 모드는 포트폴리오 안에서 1,000건마다 커밋한다.
- **멱등 반영(직접 작성):** 반영 대상은 "그 기준의 ACTIVE 반영 행이 없는 ACTIVE 거래"다. 재시작·부분 재마감은 남은 거래만 반영한다. 최종 방어선은 ACTIVE 행 조건부 유니크 인덱스다.
- **업무일 상태:** 끝날 때 보류·실패 포트폴리오가 없으면 COMPLETED, 있으면 PARTIAL, Job 수준 예외면 FAILED.
  부분 재마감으로 남은 포트폴리오가 모두 끝나면 COMPLETED.
- **사전점검:**
  - 체결 마감은 SETTLEMENT_BEFORE_TRADE, PRICE_OUT_OF_RANGE(0 < 단가 ≤ face_unit × 2, 설정값), SELL_EXCEEDS_AVAILABLE(I2), BOND_MATURED를 본다.
  - 결제 마감은 EXECUTION_NOT_POSTED를 본다.
  - 체결 마감 사전점검이 거래의 accrued_interest와 settlement_amount를 채운다.
  - 오류가 하나라도 있는 포트폴리오는 HELD이고 그 포트폴리오의 반영을 모두 건너뛴다.
- **반영 행:** quantity_delta는 매수 +수량, 매도 −수량이다. amount_delta는 장부금액 변동이다(매수 +단가환산금액, 매도 −장부 감소분). realized_pnl은 매도만 채운다.
- **스냅샷:** COMPLETED 포트폴리오의 그 기준 POSITION 행 전부를 (D, basis)로 저장한다. 부분 재마감은 새로 완료된 포트폴리오만 추가한다.
- **상태 해시:** B11 형식이다. avg_acquired_date가 NULL이면 빈 문자열을 쓴다. 기준별로 계산한다.
- **O1 정정 예외:** 체결 마감에서 HELD·FAILED된 포트폴리오는 그날 거래의 취소와 재입력을 입력 마감 플래그가 CLOSED여도 허용한다. 이때 사유는 필수다(422 REASON_REQUIRED).
- **2주차에서 빈 단계:** POST_REDEMPTION과 POST_CASHFLOWS는 3주차에 채운다. 2주차에는 아무것도 반영하지 않고 COMPLETED로 끝난다.
- **장애 주입(테스트 전용):** `PostingFaultInjector` 빈(기본 no-op)을 둔다. 테스트가 이 빈을 바꿔 특정 포트폴리오 반영 중 예외를 낸다. 설정 파일 스위치는 두지 않는다.

### J7. 반영 순서 점검 (사용자 결정 2026-12-19)

- 같은 포트폴리오·채권에서 매도가 메꾸는 매수보다 결정적 정렬상 앞서면, I2 공식은 통과해도 반영 도중 잔고가 음수가 된다.
- 체결 마감 사전점검에서 정렬 순서대로 반영을 모의한다. 아래 둘 중 하나라도 음수가 되는 시점이 있으면 그 매도를 `SELL_EXCEEDS_AVAILABLE`로 보류한다.
  - 체결 기준 잔고
  - 결제일별 결제 기준 잔고(결제일 순, 같은 결제일 안에서는 정렬 순)
- 새 규칙 이름을 만들지 않는다. 규칙 이름을 바꾸면 precheck_error CHECK 제약, 곧 스키마가 바뀌기 때문이다. 대신 detail에 "in posting order"를 적어 I2 위반과 구분한다.
- 결정적 정렬 규칙(B8)은 바꾸지 않는다.

## K. 5차 결정 (2026-12-22)

2주차 완료 판정 뒤, 3주차 구현 전에 받은 결정이다. 앞 절과 다르면 **이 절이 우선한다.** K1~K5와 K7은 사용자 승인, K6은 메인 세션 결정이다.

### K1. 만기 상환일 (B7 변경)

- 만기 상환은 체결·결제 두 기준 모두 이표 일정의 마지막 행(is_final = 'Y')의 `payment_date` = 업무일인 마감에서 반영한다.
- B7의 "만기일 = D"는 만기일이 휴일이면 어느 마감에서도 상환되지 않으므로 쓰지 않는다. 이표도 `payment_date` 기준이다.

### K2. BOND_MATURED 범위

- 체결 마감 사전점검은 trade_date ≥ 만기일이거나 **settlement_date ≥ 만기일**이면 BOND_MATURED로 보류한다.
- 결제일이 만기일 이후면 속한 이자기간이 없어 경과이자를 계산할 수 없다. 이 규칙으로 지급일 전에 모든 거래가 결제된다.

### K3. 보유기간 이자 (B4 보충)

- 결제 기준 매도 반영(trade_posting)에만 채운다. 매수와 체결 기준은 NULL이다. 만기 상환에는 계산하지 않는다.
- 보유일수 = 매도 결제일 − max(결제일이 속한 이자기간의 period_start, 매도 직전 결제 기준 avg_acquired_date). period_start는 휴일 미조정 날짜다.

### K4. 만기 상환 금액 (B5 보충)

- 원금 = 그날 거래 반영 후 수량(액면 100%). realized_pnl = 원금 − 남은 장부금액. 두 기준에 각각 기록한다.
- 반영 뒤 POSITION은 수량 0, 장부금액 0, 취득일 NULL이다. BOND_HOLDING_SUMMARY도 줄인다.
- 이표는 COUPON 행, 원금은 REDEMPTION 행으로 따로 남긴다. bond_instrument.status는 마감이 바꾸지 않는다.

### K5. 스키마와 API 계약

- V4: change_audit.reason을 VARCHAR2(500 CHAR)로 바꾼다. API가 허용하는 500자를 한글로도 저장한다.
- openapi 0.2.1: 실제 동작에 맞춘 문서 수정이다. 동작은 바뀌지 않는다.

### K6. 2주차 리뷰 이월분 (메인 세션 결정, 명세 범위 안)

- 단가환산금액이나 결제금액이 NUMBER(18,0)을 넘는 거래가 있으면 그 포트폴리오만 FAILED(사유 AMOUNT_OVERFLOW)로 끝낸다. 새 사전점검 규칙 이름은 만들지 않는다.
- I2 점검은 결제 기준 잔고와 결제 미반영 거래를 한 SQL 문장으로 읽는다. 동시에 도는 결제 마감과 겹쳐도 같은 시점의 값을 본다.
- 롤백은 그날 그 기준의 cashflow_posting도 ROLLED_BACK으로 바꾼다(A2).

### K7. 이자기간이 없는 거래 (사용자 승인 2026-12-25)

- 이표채 거래의 결제일이 속한 이자기간(period_start ≤ 결제일 < period_end)이 없으면, 체결 마감 사전점검에서 그 포트폴리오만 FAILED(사유 COUPON_PERIOD_MISSING)로 끝낸다. 발행일 전 결제가 대표적인 경우다. 매수와 매도 모두 해당하고, 할인채는 이자가 없으므로 제외한다.
- 걸러내지 않으면 체결 마감은 통과하고 결제 마감에서 보유기간 이자를 계산하지 못해 매번 실패한다. 이때는 거래를 취소할 수도 없다.
- K6과 같은 방식이다. 새 사전점검 규칙 이름을 만들지 않고, 규칙 위반이 함께 있으면 HELD가 우선이다. 정정은 O1 예외(취소와 재입력 뒤 부분 재마감)로 한다.

## L. 6차 결정: 합성 데이터와 측정 장소 (사용자 승인 2026-12-25)

H9의 빈 곳을 채운다. H9의 규모, 편중, seed는 그대로다.

| 항목 | 결정 |
| --- | --- |
| L1 기간 | 2026-01-02 ~ 2026-01-29, 20영업일. 확인이 덜 된 공휴일을 피한다 |
| L2 몰리는 날 | 10번째 영업일 2026-01-15에 전체 거래의 30%. 나머지는 19일에 고르게 나눈다 |
| L3 채권 종류 | 고정금리 80%(반기 이표), 할인채 20% |
| L4 만기 | 5%(100종목)는 기간 안에 만기 상환, 나머지는 기간 뒤 ~ 2027-12-31 |
| L5 거래 | 첫날은 매수만. 이후 매수 60%, 매도 40%. 매도는 전날까지 결제된 수량 안에서만 만들어 보류가 없게 한다 |
| L6 값의 범위 | 수량 100만~1억 원, 단가 9,000~11,000원(face_unit 10,000원당) |
| L7 통계 | 적재 직후 한 번 갱신하고 시점을 측정 기록에 남긴다 |
| L8 측정 장소 | 이 PC의 Docker. DB와 앱 컨테이너 각각 2 CPU |

- 생성기는 적재 전에 데이터를 검증한다: 지급일이 영업일인지, 이자기간이 겹치거나 비지 않는지, 마지막 회차가 하나이고 만기일에 끝나는지, 일정 금리와 채권 금리가 같은지.
- 가용 수량이 모자라 매도를 만들지 못하면 매수로 바꾼다. 실제 비율은 적재 기록에 남긴다.
- (메인 세션 결정) 매도 한 건은 남은 가용 수량의 1/4까지만 판다(최소 100만 원). 몰리는 날에도 매도할 잔고를 남기기 위해서다.

## G. 데이터 사전 초안 변경 목록

이 문서의 결정으로 데이터 사전 초안에서 바뀌는 곳이다. 스키마(1주차 Flyway) 작성 전에 초안 문서에도 반영한다.

| 테이블 | 변경 | 근거 |
| --- | --- | --- |
| 공통 | 금액 컬럼 NUMBER(18,2) → NUMBER(18,0), 원 미만 절사 | B1 |
| 공통 | ID는 테이블별 명명 SEQUENCE (CACHE 20) | B13 |
| BOND_INSTRUMENT | day_count_convention CHECK = 'ACT_ACT_ICMA' | B3 |
| BOND_COUPON_SCHEDULE | 할인채도 행 1개(coupon_rate 0, is_final Y) | B5 |
| BUSINESS_DAY | close_status에 FAILED 추가 | B9 |
| TRADE_POSTING | posting_status(ACTIVE, ROLLED_BACK), rolled_back_by 추가. UK → ACTIVE 행 조건부 유니크 인덱스. 핵심판은 posting_kind=NORMAL만 생성 | A2, B7 |
| CASHFLOW_POSTING | basis, quantity_delta, book_amount_delta, realized_pnl, posting_status, rolled_back_by 추가. 유니크 키에 basis 포함, ACTIVE 행 조건부 | A2, B5 |
| POSITION | avg_acquired_date 추가 | B4 |
| POSITION_DAY_SNAPSHOT | avg_acquired_date 추가 (롤백 시 POSITION 복원과 상태 해시에 필요) | A2, B11 |
| BUSINESS_DAY | close_status → execution_close_status, settlement_close_status 분리 | H1 |
| CLOSE_EXECUTION | basis 컬럼 추가 | H1 |
| CLOSE_STEP | step_name에 POST_REDEMPTION 추가 | H1 |
| PRECHECK_ERROR | rule_name에 EXECUTION_NOT_POSTED 추가 | H1 |
| TRADE_INTAKE | settlement_cycle(T0, T1) 추가, yield_rate 제거 | H4 |
| BOND_COUPON_SCHEDULE | period_start/end는 미조정, payment_date만 다음 영업일 조정 | H8 |
| PRECHECK_ERROR | rule_name SELL_EXCEEDS_POSITION → SELL_EXCEEDS_AVAILABLE | I2 |
