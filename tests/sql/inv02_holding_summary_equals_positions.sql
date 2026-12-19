-- INV-02: BOND_HOLDING_SUMMARY.total_quantity = 해당 채권 POSITION.quantity의 포트폴리오 합, 기준(basis)별
--   근거: docs/proposals/week0-design-proposal.md E절 INV-02, ADR-003(공유 자원 대사)
--   * 합계 행은 있는데 POSITION이 없거나, POSITION은 있는데 합계 행이 없는 경우도 FULL OUTER JOIN + NVL(0)로 잡는다.
--     (0인 합계 행과 POSITION 없음은 서로 같다고 본다)
-- 통과 조건: 결과 0행. 돌려주는 행은 어긋난 (bond_id, basis)와 양쪽 값이다.
-- JDBC로 그대로 실행하므로 세미콜론 없이 SELECT 하나로 둔다.
SELECT NVL(s.bond_id, p.bond_id)   AS bond_id,
       NVL(s.basis, p.basis)       AS basis,
       NVL(s.total_quantity, 0)    AS summary_quantity,
       NVL(p.position_quantity, 0) AS position_quantity
  FROM bond_holding_summary s
  FULL OUTER JOIN (
        SELECT bond_id, basis, SUM(quantity) AS position_quantity
          FROM position
         GROUP BY bond_id, basis
       ) p
    ON p.bond_id = s.bond_id
   AND p.basis = s.basis
 WHERE NVL(s.total_quantity, 0) <> NVL(p.position_quantity, 0)
 ORDER BY 1, 2
