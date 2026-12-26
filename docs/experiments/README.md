# 측정 실행 방법

규칙은 `docs/conventions/measurement-protocol.md`를 따른다. 원자료는 `raw/`에 두고 덮어쓰지 않는다. 절대 수치는 운영 환경과 무관하다.

## 준비

1. Docker Desktop을 켜고 다른 무거운 프로그램을 닫는다.
2. `.env`에 DB 비밀번호를 정한다(`.env.example` 참고).
3. 앱을 빌드하고 띄운다. 처음 기동할 때 스키마와 업무일이 만들어진다.

```bash
./gradlew :modules:app:bootJar
docker compose -f docker-compose.yml -f docker-compose.measure.yml up -d
```

## 적재

빈 스키마에만 넣을 수 있다. `BONDFLOW_DB_PASSWORD` 환경변수가 필요하다.

```bash
./gradlew :tools:seed:run --args="--trades 1000000 --commit $(git rev-parse HEAD)"
```

## baseline 측정

앞선 9영업일을 마감한 뒤 거래가 몰린 날(2026-01-15)의 체결 마감과 결제 마감을 각각 1회 버리고 5회 잰다. 회차 사이에는 롤백 API로 되돌린다.

```bash
java tools/measure/Baseline.java --out docs/experiments/raw/baseline-1m.csv --commit $(git rev-parse HEAD)
```

회차마다 상태 해시가 같고, 보류가 없고, 대사가 통과하지 않으면 도구가 멈춘다.

## 해석할 때 주의할 점

- 경과시간은 마감 실행의 시작~종료 시각이다. 사전점검, 반영, 상환·이표, 스냅샷과 해시 계산을 모두 포함한다.
- 최대 힙은 GC 직전 사용량의 최댓값이다. GC 사이의 순간값은 알 수 없다.
- 롤백은 반영 행을 지우지 않으므로 회차가 늘수록 ROLLED_BACK 행이 쌓인다. 회차별 경과시간이 계속 늘면 이 영향을 먼저 의심한다.
- 통계는 적재 직후 한 번만 갱신한다(L7). 이때 잔고와 반영 테이블은 비어 있다.
- 이표와 상환은 모드와 상관없이 마감 단계 하나가 한 트랜잭션이다.
- 실행마다 이미지 다이제스트를 함께 남긴다: `docker image inspect --format '{{index .RepoDigests 0}}' eclipse-temurin:21-jre`
- cold 측정, 실행계획, redo·undo, 대기 이벤트는 이 도구가 재지 않는다. 따로 재기 전까지 NOT_MEASURED다.
