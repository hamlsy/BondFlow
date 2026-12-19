-- INV-01: POSITION = 시작 잔고(0) + ACTIVE 반영(거래 + 현금흐름)의 순변동, 기준(basis)별
--   근거: docs/proposals/week0-design-proposal.md E절 INV-01, H6(시작 잔고 0), A2(ACTIVE 행만 유효)
--   * TRADE_POSTING은 TRADE_INTAKE에서 portfolio_id, bond_id를 얻는다. amount_delta를 장부금액 변동으로 본다.
--   * CASHFLOW_POSTING은 quantity_delta, book_amount_delta를 그대로 쓴다(이표는 CHECK로 0).
--   * ROLLED_BACK 행은 제외한다.
--   * 반영은 있는데 POSITION 행이 없거나, POSITION 행은 있는데 반영이 없는 경우도 FULL OUTER JOIN + NVL(0)로 잡는다.
--     (수량·장부금액이 모두 0인 POSITION 행과 반영 없음은 서로 같다고 본다)
-- 통과 조건: 결과 0행. 돌려주는 행은 어긋난 (portfolio_id, bond_id, basis)와 양쪽 값이다.
-- JDBC로 그대로 실행하므로 세미콜론 없이 SELECT 하나로 둔다.
SELECT NVL(p.portfolio_id, m.portfolio_id) AS portfolio_id,
       NVL(p.bond_id, m.bond_id)           AS bond_id,
       NVL(p.basis, m.basis)               AS basis,
       NVL(p.quantity, 0)                  AS position_quantity,
       NVL(m.quantity_delta, 0)            AS posting_quantity,
       NVL(p.book_amount, 0)               AS position_book_amount,
       NVL(m.book_amount_delta, 0)         AS posting_book_amount
  FROM position p
  FULL OUTER JOIN (
        SELECT x.portfolio_id, x.bond_id, x.basis,
               SUM(x.quantity_delta)    AS quantity_delta,
               SUM(x.book_amount_delta) AS book_amount_delta
          FROM (
                SELECT t.portfolio_id, t.bond_id, tp.basis,
                       tp.quantity_delta, tp.amount_delta AS book_amount_delta
                  FROM trade_posting tp
                  JOIN trade_intake t ON t.trade_id = tp.trade_id
                 WHERE tp.posting_status = 'ACTIVE'
                UNION ALL
                SELECT cp.portfolio_id, cp.bond_id, cp.basis,
                       cp.quantity_delta, cp.book_amount_delta
                  FROM cashflow_posting cp
                 WHERE cp.posting_status = 'ACTIVE'
               ) x
         GROUP BY x.portfolio_id, x.bond_id, x.basis
       ) m
    ON m.portfolio_id = p.portfolio_id
   AND m.bond_id = p.bond_id
   AND m.basis = p.basis
 WHERE NVL(p.quantity, 0) <> NVL(m.quantity_delta, 0)
    OR NVL(p.book_amount, 0) <> NVL(m.book_amount_delta, 0)
 ORDER BY 1, 2, 3
