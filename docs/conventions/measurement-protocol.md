# 측정 프로토콜 (모든 실험 공통)

근거: Notion 명세 "6주 핵심판 > 측정 프로토콜", "실험 기록과 Oracle 진단", 3차 결정 "측정 환경"·"청크 크기".

## 반복과 기록

- 같은 조건에서 1회 버리고 warm 5회 측정한다. cold는 버퍼 캐시를 비운 뒤 따로 잰다.
- 중앙값과 최댓값을 기록한다.
- 한 번에 변수 하나만 바꾼다.
- 전후 상태 해시(POSITION SHA-256)가 같아야 결과로 인정한다.

## 실행마다 남길 항목

| 항목 | 예 |
| --- | --- |
| seed | 42 |
| 입력 건수(거래 수) | 100,000 / 1,000,000 |
| 데이터 분포 | 포트폴리오 100, 채권 2,000, 업무일 20, Zipf s=1.1, 업무일 1개에 30% |
| 통계 갱신 시점 | 적재 직후 / 미갱신 |
| DB 이미지 태그 | gvenzl/oracle-free:23.26.4-faststart |
| DB 제한 | 2 CPU / 2GB |
| 앱 실행 환경 | 컨테이너 2 CPU, -Xmx1g, GC 로그(-Xlog:gc*) |
| 로직 버전 | 커밋 해시 |
| 마감 설정 | 반영 모드(NAIVE/CHUNK), 청크 크기, fetchSize, 잠금 순서, 병렬도 |
| SQL | 문장, 바인드, 힌트 |
| 캐시 상태 | warm / cold |

## 기본값

- 청크 1,000건, fetchSize 1,000. 바꾸는 것은 S07·P07 실험에서만.
- 개발은 호스트에서, 측정은 앱도 컨테이너에서 한다.

## 수집 지표 (가능한 범위)

경과시간, 건/초, DBMS_XPLAN.DISPLAY_CURSOR(ALLSTATS LAST)의 E-Rows/A-Rows/Buffers, redo, undo, 대기 이벤트, V$SESSION blocking_session, 최대 힙, GC 정지 시간, 커넥션 풀 사용률.

## 쓰는 법

- 절대 수치는 운영과 무관하다고 명시한다. 실행계획과 상대 비교로만 말한다.
- 재지 않은 항목은 `NOT_MEASURED`로 쓴다. 측정 파일에 없는 수치를 문서에 쓰지 않는다.
- baseline은 흔한 실무 구현(건별 MyBatis 루프, selectList 후 일괄 커밋)으로 두고 근거를 ADR-004로 남긴다.
- 원자료는 `docs/experiments/raw/`에, 보고서는 `docs/experiments/S0x.md`·`P0x.md`에 둔다.
