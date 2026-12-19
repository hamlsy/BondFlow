# ADR-001. 마감은 Spring Batch로 구현한다

- 상태: 채택 (명세 확정 환경, 2026-12-16 / 보완 2026-12-17)
- 근거 문서: Notion 명세 "확정 환경", 확정 결정 A4·2차 결정, `docs/proposals/week0-design-proposal.md` A4·H절

## 맥락

마감은 거래를 기준(체결·결제)별로 반영하고 스냅샷을 남기는 대량 처리다. 실행 이력, 실패 지점부터의 재시작, 청크 커밋, 포트폴리오 단위 분할이 필요하다. 이 기능을 직접 만들면 재시작 지점 관리가 마감 코드에 섞인다.

## 결정

- 마감은 Spring Batch 6 Job 하나로 만들고, 같은 Job을 `basis=EXECUTION|SETTLEMENT` 파라미터로 기준별 실행한다. 결제 마감 D는 체결 마감 D가 COMPLETED일 때만 시작한다.
- Step: 사전점검 → 반영(체결은 거래 반영과 만기 상환, 결제는 거래 반영과 이표·만기 상환) → 스냅샷.
- 읽기는 MyBatisCursorItemReader, 쓰기는 MyBatisBatchItemWriter가 기본이다. 청크 1,000건, fetchSize 1,000.
- 반영 Step은 설정으로 두 모드를 전환한다. `CHUNK`(기본)와 `NAIVE`(baseline: selectList, 건별 처리, 일괄 커밋). 두 모드의 상태 해시가 같아야 통과로 본다. baseline 선택 근거는 ADR-004로 따로 남긴다.
- 업무용 CLOSE_EXECUTION, CLOSE_STEP은 화면과 감사용으로 둔다. 하트비트는 Chunk/Step 리스너에서 별도 트랜잭션(REQUIRES_NEW)으로 기록한다.
- 잠금 순서, 멱등 반영, 사전점검은 Spring Batch에 맡기지 않고 직접 구현한다.
- 마감과 재시작은 항상 사람이 API로 시작한다. 같은 프로세스에서 JobLauncher를 호출한다.

## 대안

- 직접 구현한 루프와 상태 테이블: 재시작 지점, 실행 이력을 직접 관리해야 한다. 채택하지 않음.
- 예약 배치: 핵심 마감은 수동 시작이 원칙이라 쓰지 않는다.

## 결과

- Spring Batch 메타 테이블이 Oracle 스키마에 추가된다(1~2주차 Flyway로 생성).
- 성능 영향은 NOT_MEASURED. 3주차 baseline과 5주차 실험(P01, S06, S07)에서 잰다.
