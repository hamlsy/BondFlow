-- INV-03: 완료된 업무일 스냅샷 = 그날 마감 직후 POSITION, 기준(basis)별
--   근거: docs/proposals/week0-design-proposal.md E절 INV-03(필수 테스트 3), H1(기준별), J6(스냅샷 = COMPLETED 포트폴리오의
--         그 기준 POSITION 행 전부), api/openapi.yaml /api/reconciliation(마지막 COMPLETED 업무일에서만 검사)
--   * 검사 대상 (업무일, 기준): 그 기준에서 마감 상태가 NOT_STARTED가 아닌 가장 늦은 업무일이 COMPLETED일 때 그 업무일.
--     그 뒤 날이 시작됐으면(RUNNING·PARTIAL·FAILED·COMPLETED) POSITION이 이미 움직였으므로 "마감 직후"가 아니다.
--     그 기준의 가장 늦은 시작일이 COMPLETED가 아니면 그 기준은 검사하지 않는다(0행).
--   * basis 리터럴은 VARCHAR2로 CAST한다(UNION ALL의 CHAR 리터럴은 길이가 다르면 공백이 채워져 VARCHAR2 컬럼과 같지 않다).
--   * 비교 컬럼: quantity, book_amount, avg_acquired_date(NULL끼리는 같다). accrued_interest는 POSITION에 없어 비교하지 않는다.
--   * 스냅샷은 POSITION 행 전부를 담으므로 수량 0 행도 빠지면 불일치다(INV-01과 달리 0 = 없음으로 보지 않는다).
-- 통과 조건: 결과 0행. 돌려주는 행은 어긋난 (biz_date, basis, portfolio_id, bond_id)와 양쪽 값이다.
-- JDBC로 그대로 실행하므로 세미콜론 없이 SELECT 하나로 둔다.
WITH last_started AS (
        SELECT CAST('EXECUTION' AS VARCHAR2(10)) AS basis, MAX(biz_date) AS biz_date
          FROM business_day
         WHERE execution_close_status <> 'NOT_STARTED'
        UNION ALL
        SELECT CAST('SETTLEMENT' AS VARCHAR2(10)) AS basis, MAX(biz_date) AS biz_date
          FROM business_day
         WHERE settlement_close_status <> 'NOT_STARTED'
     ),
     target AS (
        SELECT ls.basis, ls.biz_date
          FROM last_started ls
          JOIN business_day bd ON bd.biz_date = ls.biz_date
         WHERE (ls.basis = 'EXECUTION' AND bd.execution_close_status = 'COMPLETED')
            OR (ls.basis = 'SETTLEMENT' AND bd.settlement_close_status = 'COMPLETED')
     ),
     snap AS (
        SELECT s.biz_date, s.basis, s.portfolio_id, s.bond_id, s.quantity, s.book_amount, s.avg_acquired_date
          FROM position_day_snapshot s
          JOIN target t ON t.basis = s.basis AND t.biz_date = s.biz_date
     ),
     pos AS (
        SELECT t.biz_date, p.basis, p.portfolio_id, p.bond_id, p.quantity, p.book_amount, p.avg_acquired_date
          FROM position p
          JOIN target t ON t.basis = p.basis
     )
SELECT NVL(s.biz_date, p.biz_date)         AS biz_date,
       NVL(s.basis, p.basis)               AS basis,
       NVL(s.portfolio_id, p.portfolio_id) AS portfolio_id,
       NVL(s.bond_id, p.bond_id)           AS bond_id,
       s.quantity                          AS snapshot_quantity,
       p.quantity                          AS position_quantity,
       s.book_amount                       AS snapshot_book_amount,
       p.book_amount                       AS position_book_amount,
       s.avg_acquired_date                 AS snapshot_avg_acquired_date,
       p.avg_acquired_date                 AS position_avg_acquired_date
  FROM snap s
  FULL OUTER JOIN pos p
    ON p.basis = s.basis
   AND p.portfolio_id = s.portfolio_id
   AND p.bond_id = s.bond_id
 WHERE s.portfolio_id IS NULL
    OR p.portfolio_id IS NULL
    OR s.quantity <> p.quantity
    OR s.book_amount <> p.book_amount
    OR DECODE(s.avg_acquired_date, p.avg_acquired_date, 0, 1) = 1
 ORDER BY 1, 2, 3, 4
