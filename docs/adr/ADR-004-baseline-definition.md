# ADR-004. baseline 정의: NAIVE 반영 모드

- 상태: 채택
- 근거 문서: Notion 명세 "측정 프로토콜", 확정 결정 A4, `docs/proposals/week0-design-proposal.md` I3·L절

## 맥락

개선 전후를 비교하려면 출발점이 필요하다. 일부러 느리게 만든 코드를 baseline으로 두면 개선 폭이 부풀려진다. 흔히 볼 수 있는 구현이어야 한다.

## 결정

- baseline은 `bondflow.close.posting-mode=NAIVE`다. 반영할 거래를 `selectList`로 한 번에 읽고, 건별로 반영하고, Step 끝에서 한 번 커밋한다.
- NAIVE와 CHUNK는 반영 Step만 다르다. 사전점검, 이표·상환, 스냅샷, 해시 계산은 같은 코드이고, 두 모드의 상태 해시가 같아야 한다.
- fetchSize는 두 모드 모두 1,000이다(I3). 드라이버 기본값 10과의 비교는 P07에서 따로 한다.
- baseline 전에는 조회용 인덱스와 힌트를 넣지 않는다.

## 한계

- fetchSize를 1,000으로 두어, 드라이버 기본값을 쓰는 구현보다는 조회가 유리하다.
- CHUNK 모드도 지금은 건별로 쓴다. 명세가 기본으로 둔 `MyBatisBatchItemWriter`를 쓰지 않으므로, 두 모드의 차이는 읽기 방식과 커밋 단위다. 배치 쓰기의 효과는 S06에서 따로 잰다.
- 수치: NOT_MEASURED.
