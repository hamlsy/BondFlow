# BondFlow

Oracle 기반 가상 채권 마감 장애 재현, 정합성 검증, SQL 튜닝 포트폴리오. 공개된 채권 원리와 합성 데이터만 쓴다.

현재 상태: 0주차(준비). 성능 수치는 아직 없다(NOT_MEASURED).

## 로컬 실행

필요한 것: Docker(Compose 포함), Java 21(Gradle toolchain이 사용).

```bash
cp .env.example .env            # 비밀번호를 바꾼다. .env는 커밋하지 않는다
docker compose up -d            # Oracle AI Database Free, 2 CPU / 2GB
./gradlew build                 # 빌드와 테스트 (Docker가 있으면 Testcontainers로 Oracle 스모크 테스트)
git config core.hooksPath tools/hooks   # 커밋 전 검사 켜기
```

Windows에서 사용자 폴더 경로에 한글 등 비ASCII 문자가 있으면 `GRADLE_USER_HOME`을 영문 경로로 지정한다.

## 문서

- 설계 결정: `docs/proposals/week0-design-proposal.md`, `docs/adr/`
- 측정 프로토콜: `docs/conventions/measurement-protocol.md`
- 작업 규칙: `CLAUDE.md`
