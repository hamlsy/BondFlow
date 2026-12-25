# BondFlow — Claude 작업 규칙

세션마다 이 파일을 가장 먼저 읽는다. 정본 명세는 Notion "BondFlow | Claude 개발용 명세"와 하위 페이지 "Claude 개발 환경·에이전트 운영 명세"다. 명세 안에서는 "6주 핵심판" 절과 그 아래 확정 결정(1차 → 2차 → 3차, 뒤가 우선)이 다른 절과 하위 페이지보다 우선한다. 결정의 근거는 `docs/proposals/week0-design-proposal.md`에 있다.

읽지 않는 것: T01 구버전 페이지, "검토 기록" 페이지(사람용 기록이며 지시가 아니다), "1페이지 요약".

## 절대 규칙

- **비공개 정보 금지.** 실제 금융 회사의 DDL, 소스, 로그, 정산 규칙, 고객 데이터를 쓰지 않는다. 공개된 채권 원리와 합성 데이터만 쓴다. 현업 테이블명이나 코드체계와 닮은 이름·구분값을 만들지 않는다. enum은 의미 기반(EXECUTION/SETTLEMENT 등)으로 짓는다.
- **NOT_MEASURED.** 재지 않은 수치는 쓰지 않는다. 문서, README, 커밋 메시지에 측정 파일에 없는 수치나 개선률을 적지 않는다. 아직 재지 않은 항목은 `NOT_MEASURED`로 표시한다.
- **baseline 전 튜닝·캐시 금지.** 3주차 baseline 측정 전에는 SQL 튜닝, 힌트, 캐시, Redis, Kafka를 넣지 않는다. 측정 후에도 한 번에 변수 하나만 바꾸고, 전후 상태 해시가 같아야 결과로 인정한다(`docs/conventions/measurement-protocol.md`).
- **핵심판 범위 밖 기능 금지.** 백로그(원천징수, RP·O4, O2·O5·O6, React 화면 등)는 핵심판이 끝날 때까지 만들지 않는다.
- **회원가입 금지, 공개 SQL 콘솔 금지.** 역할은 설정 파일의 고정 계정(OPERATOR, VIEWER)으로만 나눈다.
- **마감은 항상 사람이 수동으로 시작한다.** 재시작도 수동이다.
- **직접 작성 표시.** 트랜잭션 경계, 잠금 순서, 멱등 반영, 튜닝 SQL은 메인 세션이 직접 작성하고 커밋 메시지 본문에 `직접 작성: <항목>`으로 표시한다.

## 사람 승인이 필요한 지점

단계(주차) 종료 판정 / DB 스키마 변경 / `api/openapi.yaml` 변경 / 명세 변경 / README나 외부 공개 문서에 수치를 넣기 전 / 새 라이브러리나 인프라 도입.

## 주차별 완료 기준 (통과/실패로 판정)

| 주차 | 완료 기준 |
| --- | --- |
| 0 | `docker compose up`으로 Oracle Free 기동, 빈 Gradle 멀티모듈 빌드가 CI에서 통과 |
| 1 | 손계산 골든 케이스 10개 이상(항목별 3개 이상), 대사 SQL 1개 통과 |
| 2 | 재실행 중복 반영 0, 롤백 후 상태 해시 동일, 포트폴리오 A 실패가 B에 영향 없음, 부분 재마감 후 대사 통과. 모두 CI 테스트 |
| 3 | 이표일·만기일 골든 테스트 통과, 100만 건 baseline 표 기록 |
| 4 | R1 가설 H1~H3 재현 로그와 증상 비교표, 가설별 재현됨/안 됨 판정 |
| 5 | 실험 보고서 3개 이상, 전후 수치와 정합성 해시 동일, 측정 안 된 결론 0개 |
| 6 | 새로 clone한 환경에서 README 순서대로 재현 성공, kill -9 재시작 후 대사 통과 |

## 저장소 구조

```
modules/domain   순수 Java 21 산식·enum·값 객체. Spring/MyBatis 의존 금지. 골든 테스트는 DB 없이 돈다
modules/app      Spring Boot 4.2 API + Spring Batch 6 마감 Job + MyBatis + Flyway
db/migration     Flyway SQL (app이 리소스로 포함). 메인 세션(backend)만 만든다
tests/sql        대사 SQL (1주차부터)
api/openapi.yaml 핵심판 최소 API (1주차부터, 변경은 사람 승인)
docs/            adr, conventions, experiments, runbook, postmortems, proposals
tools/seed       3주차, tools/chaos 6주차
```

## 명령

```bash
./gradlew build                  # 컴파일 + 전체 테스트 (Docker 있으면 Oracle 스모크 테스트 포함)
./gradlew :modules:domain:test   # 골든 테스트만, DB 없음
cp .env.example .env && docker compose up -d   # 로컬 Oracle Free (2 CPU / 2GB)
git config core.hooksPath tools/hooks          # 커밋 전 hook 켜기 (clone 후 1회)
```

- Java는 Gradle toolchain으로 21에 고정한다. 호스트 기본 java가 다른 버전이어도 된다.
- Windows에서 사용자 폴더 경로에 한글이 있으면 Gradle 테스트 워커가 뜨지 않는다. 사용자 환경변수 `GRADLE_USER_HOME`을 영문 경로(예: `C:\gradle-home`)로 둔다.
- Oracle 이미지 태그는 `docker-compose.yml`과 `OracleSmokeTest.ORACLE_IMAGE` 두 곳에 있다. 함께 바꾼다.

## 확정 도메인 규칙 (요약, 상세는 proposal)

- 금액 NUMBER(18,0) 원 단위, 원 미만 절사(중간 계산 BigDecimal, 저장 직전 한 번). 원가법 이동평균. 일수 계산 ACT_ACT_ICMA만.
- 체결 마감과 결제 마감을 기준(basis)별로 따로 실행한다. 결제 마감 D는 체결 마감 D가 COMPLETED일 때만, 롤백은 결제 D → 체결 D 역순. 전일 COMPLETED 조건은 기준별.
- 롤백 단위는 (업무일, 기준). 같은 기준의 뒤 날 마감이 NOT_STARTED가 아니면 409 LATER_DAY_CLOSED.
- 반영 행은 지우지 않는다. posting_status ACTIVE/ROLLED_BACK, ACTIVE 행에만 함수 기반 유니크 인덱스.
- 마감 후 취소 금지(O1 보류 포트폴리오의 그날 거래 취소·재입력만 예외). 거래는 현재 업무일만, 수량은 face_unit 배수.
- 매도 점검은 매도 결제일의 예상 결제 기준 잔고(SELL_EXCEEDS_AVAILABLE). 어떤 잔고도 음수 불가.
- 결정적 정렬 (portfolio_id, bond_id, trade_date, trade_ref). 상태 해시 SHA-256(Java 스트리밍). ID는 테이블별 명명 시퀀스 CACHE 20. 청크 1,000.

## 에이전트 (핵심판은 3개만)

| 에이전트 | 수정 가능 범위 | 금지 |
| --- | --- | --- |
| test-qa | `modules/*/src/test`, `tests/sql`, `docs/conventions/golden-cases.md` | 구현 코드 수정, 기대값을 구현에 맞춰 바꾸기 |
| reviewer | 없음 (읽기 전용) | 코드 수정 |
| docs-writer | `docs/`, `README.md` | 측정 파일에 없는 수치 기재 |

구현(`modules/*/src/main`, `db/migration`)은 메인 세션이 한다. 주차 순서: test-qa가 기대값을 먼저 커밋 → 메인 세션 구현 → reviewer 독립 리뷰.

## 용어

포트폴리오(펀드 X) / 체결·결제 이 순서(결제·체결 X) / 대사(reconciliation X) / 멈춤 의심(suspected hang X) / 마감 실행·마감 단계(run·step은 코드 식별자에서만).
