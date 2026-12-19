-- BondFlow 핵심판 스키마 (초안, 승인 전)
-- 근거: Claude Doc "BondFlow 데이터 사전 초안" rev 25, docs/proposals/week0-design-proposal.md (A2, B1~B11, H, I)
-- 원칙
--   * 금액 NUMBER(18,0) 원 단위, 수량 NUMBER(18,0) 액면금액(초안 NUMBER(20,0)에서 변경 제안: Java long 범위와 맞춤)
--   * 상태값은 의미 기반 영문 + CHECK. 숫자 코드 없음
--   * ID는 테이블별 명명 시퀀스(CACHE 20)
--   * 인덱스는 PK, UK, 반영 테이블의 ACTIVE 조건부 유니크만 둔다. 조회용 인덱스는 baseline 측정 뒤(S01)
--   * Spring Batch 메타 테이블은 2주차에 따로 만든다

-- ===================== 시퀀스 =====================
CREATE SEQUENCE participant_seq       START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE portfolio_seq         START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE bond_instrument_seq   START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE trade_intake_seq      START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE trade_posting_seq     START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE cashflow_posting_seq  START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE close_execution_seq   START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE close_step_seq        START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE precheck_error_seq    START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;
CREATE SEQUENCE change_audit_seq      START WITH 1 INCREMENT BY 1 CACHE 20 NOCYCLE;

-- ===================== 기준 정보 =====================
CREATE TABLE participant (
    participant_id    NUMBER(19)     NOT NULL,
    participant_name  VARCHAR2(100)  NOT NULL,
    participant_type  VARCHAR2(20)   NOT NULL,
    created_at        TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_participant PRIMARY KEY (participant_id),
    CONSTRAINT ck_participant_type CHECK (participant_type IN ('BANK', 'SECURITIES', 'INSURANCE', 'ASSET_MANAGER', 'CORPORATE'))
);

CREATE TABLE portfolio (
    portfolio_id      NUMBER(19)     NOT NULL,
    participant_id    NUMBER(19)     NOT NULL,
    portfolio_code    VARCHAR2(20)   NOT NULL,
    portfolio_name    VARCHAR2(100)  NOT NULL,
    status            VARCHAR2(10)   NOT NULL,
    created_at        TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_portfolio PRIMARY KEY (portfolio_id),
    CONSTRAINT uk_portfolio_code UNIQUE (portfolio_code),
    CONSTRAINT fk_portfolio_participant FOREIGN KEY (participant_id) REFERENCES participant (participant_id),
    CONSTRAINT ck_portfolio_status CHECK (status IN ('ACTIVE', 'CLOSED'))
);

CREATE TABLE bond_instrument (
    bond_id               NUMBER(19)     NOT NULL,
    bond_code             VARCHAR2(20)   NOT NULL,
    bond_name             VARCHAR2(100)  NOT NULL,
    bond_type             VARCHAR2(10)   NOT NULL,
    issue_date            DATE           NOT NULL,
    maturity_date         DATE           NOT NULL,
    coupon_rate           NUMBER(9,6)    NOT NULL,  -- 비율(3.5% = 0.035000)
    coupon_frequency      NUMBER(2)      NOT NULL,
    face_unit             NUMBER(10)     NOT NULL,
    day_count_convention  VARCHAR2(20)   NOT NULL,
    status                VARCHAR2(10)   NOT NULL,
    CONSTRAINT pk_bond_instrument PRIMARY KEY (bond_id),
    CONSTRAINT uk_bond_code UNIQUE (bond_code),
    CONSTRAINT ck_bond_type CHECK (bond_type IN ('FIXED', 'ZERO')),
    CONSTRAINT ck_bond_dates CHECK (maturity_date > issue_date),
    CONSTRAINT ck_bond_coupon CHECK (
        (bond_type = 'FIXED' AND coupon_frequency IN (1, 2, 4) AND coupon_rate > 0)
        OR (bond_type = 'ZERO' AND coupon_frequency = 0 AND coupon_rate = 0)),
    CONSTRAINT ck_bond_face_unit CHECK (face_unit > 0),
    CONSTRAINT ck_bond_day_count CHECK (day_count_convention = 'ACT_ACT_ICMA'),
    CONSTRAINT ck_bond_status CHECK (status IN ('ACTIVE', 'MATURED'))
);

CREATE TABLE bond_coupon_schedule (
    bond_id        NUMBER(19)   NOT NULL,
    coupon_seq     NUMBER(5)    NOT NULL,
    period_start   DATE         NOT NULL,  -- 휴일 미조정
    period_end     DATE         NOT NULL,  -- 휴일 미조정
    payment_date   DATE         NOT NULL,  -- 다음 영업일로 조정된 지급일
    coupon_rate    NUMBER(9,6)  NOT NULL,
    is_final       CHAR(1)      NOT NULL,
    CONSTRAINT pk_bond_coupon_schedule PRIMARY KEY (bond_id, coupon_seq),
    CONSTRAINT fk_coupon_schedule_bond FOREIGN KEY (bond_id) REFERENCES bond_instrument (bond_id),
    CONSTRAINT ck_coupon_seq CHECK (coupon_seq >= 1),
    CONSTRAINT ck_coupon_period CHECK (period_end > period_start AND payment_date >= period_end),
    CONSTRAINT ck_coupon_rate CHECK (coupon_rate >= 0),
    CONSTRAINT ck_coupon_is_final CHECK (is_final IN ('Y', 'N'))
);

CREATE TABLE business_day (
    biz_date                 DATE          NOT NULL,
    is_business_day          CHAR(1)       NOT NULL,
    intake_status            VARCHAR2(10)  NOT NULL,
    execution_close_status   VARCHAR2(12)  NOT NULL,
    settlement_close_status  VARCHAR2(12)  NOT NULL,
    updated_at               TIMESTAMP     DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_business_day PRIMARY KEY (biz_date),
    CONSTRAINT ck_business_day_date CHECK (biz_date = TRUNC(biz_date)),
    CONSTRAINT ck_is_business_day CHECK (is_business_day IN ('Y', 'N')),
    CONSTRAINT ck_intake_status CHECK (intake_status IN ('OPEN', 'CLOSED')),
    CONSTRAINT ck_execution_close_status CHECK (
        execution_close_status IN ('NOT_STARTED', 'RUNNING', 'PARTIAL', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_settlement_close_status CHECK (
        settlement_close_status IN ('NOT_STARTED', 'RUNNING', 'PARTIAL', 'COMPLETED', 'FAILED')),
    -- 결제 마감 D는 체결 마감 D가 COMPLETED여야 시작한다(H2)
    CONSTRAINT ck_close_order CHECK (
        settlement_close_status = 'NOT_STARTED' OR execution_close_status = 'COMPLETED')
);

-- ===================== 거래와 잔고 =====================
CREATE TABLE trade_intake (
    trade_id           NUMBER(19)     NOT NULL,
    trade_ref          VARCHAR2(40)   NOT NULL,
    portfolio_id       NUMBER(19)     NOT NULL,
    bond_id            NUMBER(19)     NOT NULL,
    side               VARCHAR2(4)    NOT NULL,
    trade_date         DATE           NOT NULL,
    settlement_cycle   VARCHAR2(2)    NOT NULL,
    settlement_date    DATE           NOT NULL,
    quantity           NUMBER(18,0)   NOT NULL,
    clean_price        NUMBER(12,3)   NOT NULL,
    accrued_interest   NUMBER(18,0),
    settlement_amount  NUMBER(18,0),
    status             VARCHAR2(10)   NOT NULL,
    cancelled_at       TIMESTAMP,
    created_by         VARCHAR2(30)   NOT NULL,
    created_at         TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_trade_intake PRIMARY KEY (trade_id),
    CONSTRAINT uk_trade_ref UNIQUE (trade_ref),
    CONSTRAINT fk_trade_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (portfolio_id),
    CONSTRAINT fk_trade_bond FOREIGN KEY (bond_id) REFERENCES bond_instrument (bond_id),
    CONSTRAINT fk_trade_business_day FOREIGN KEY (trade_date) REFERENCES business_day (biz_date),
    CONSTRAINT ck_trade_side CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT ck_trade_cycle CHECK (settlement_cycle IN ('T0', 'T1')),
    CONSTRAINT ck_trade_dates CHECK (settlement_date >= trade_date),
    CONSTRAINT ck_trade_quantity CHECK (quantity > 0),
    CONSTRAINT ck_trade_price CHECK (clean_price > 0),
    CONSTRAINT ck_trade_status CHECK (status IN ('ACTIVE', 'CANCELLED')),
    CONSTRAINT ck_trade_cancelled_at CHECK (
        (status = 'ACTIVE' AND cancelled_at IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL))
);

CREATE TABLE close_execution (
    close_execution_id    NUMBER(19)      NOT NULL,
    biz_date              DATE            NOT NULL,
    basis                 VARCHAR2(10)    NOT NULL,
    job_execution_id      NUMBER(19),
    close_scope           VARCHAR2(10)    NOT NULL,
    status                VARCHAR2(12)    NOT NULL,
    requested_by          VARCHAR2(30)    NOT NULL,
    started_at            TIMESTAMP,
    ended_at              TIMESTAMP,
    processed_count       NUMBER(12)      DEFAULT 0 NOT NULL,
    held_portfolio_count  NUMBER(8)       DEFAULT 0 NOT NULL,
    state_hash            VARCHAR2(64),
    logic_version         VARCHAR2(40)    NOT NULL,
    failure_reason        VARCHAR2(1000),
    CONSTRAINT pk_close_execution PRIMARY KEY (close_execution_id),
    CONSTRAINT fk_close_execution_day FOREIGN KEY (biz_date) REFERENCES business_day (biz_date),
    CONSTRAINT ck_close_execution_basis CHECK (basis IN ('EXECUTION', 'SETTLEMENT')),
    CONSTRAINT ck_close_execution_scope CHECK (close_scope IN ('FULL', 'PARTIAL')),
    CONSTRAINT ck_close_execution_status CHECK (status IN ('REQUESTED', 'RUNNING', 'COMPLETED', 'PARTIAL', 'FAILED'))
);

CREATE TABLE trade_posting (
    posting_id          NUMBER(19)     NOT NULL,
    trade_id            NUMBER(19)     NOT NULL,
    basis               VARCHAR2(10)   NOT NULL,
    posting_kind        VARCHAR2(10)   NOT NULL,
    posting_status      VARCHAR2(12)   NOT NULL,
    rolled_back_by      NUMBER(19),
    biz_date            DATE           NOT NULL,
    close_execution_id  NUMBER(19)     NOT NULL,
    quantity_delta      NUMBER(18,0)   NOT NULL,
    amount_delta        NUMBER(18,0)   NOT NULL,
    realized_pnl        NUMBER(18,0),
    holding_interest    NUMBER(18,0),
    created_at          TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_trade_posting PRIMARY KEY (posting_id),
    CONSTRAINT fk_trade_posting_trade FOREIGN KEY (trade_id) REFERENCES trade_intake (trade_id),
    CONSTRAINT fk_trade_posting_close FOREIGN KEY (close_execution_id) REFERENCES close_execution (close_execution_id),
    CONSTRAINT fk_trade_posting_rollback FOREIGN KEY (rolled_back_by) REFERENCES close_execution (close_execution_id),
    CONSTRAINT ck_trade_posting_basis CHECK (basis IN ('EXECUTION', 'SETTLEMENT')),
    CONSTRAINT ck_trade_posting_kind CHECK (posting_kind IN ('NORMAL', 'REVERSAL')),
    CONSTRAINT ck_trade_posting_status CHECK (
        (posting_status = 'ACTIVE' AND rolled_back_by IS NULL)
        OR (posting_status = 'ROLLED_BACK' AND rolled_back_by IS NOT NULL))
);

-- ACTIVE 행에만 걸리는 멱등 키(A2). 세 식이 모두 NULL인 ROLLED_BACK 행은 인덱스에 들어가지 않는다.
CREATE UNIQUE INDEX ux_trade_posting_active ON trade_posting (
    CASE WHEN posting_status = 'ACTIVE' THEN trade_id END,
    CASE WHEN posting_status = 'ACTIVE' THEN basis END,
    CASE WHEN posting_status = 'ACTIVE' THEN posting_kind END
);

CREATE TABLE cashflow_posting (
    cashflow_posting_id  NUMBER(19)     NOT NULL,
    portfolio_id         NUMBER(19)     NOT NULL,
    bond_id              NUMBER(19)     NOT NULL,
    coupon_seq           NUMBER(5)      NOT NULL,
    event_type           VARCHAR2(10)   NOT NULL,
    basis                VARCHAR2(10)   NOT NULL,
    payment_date         DATE           NOT NULL,
    base_quantity        NUMBER(18,0)   NOT NULL,
    coupon_amount        NUMBER(18,0)   NOT NULL,
    principal_amount     NUMBER(18,0)   NOT NULL,
    quantity_delta       NUMBER(18,0)   NOT NULL,
    book_amount_delta    NUMBER(18,0)   NOT NULL,
    realized_pnl         NUMBER(18,0),
    posting_status       VARCHAR2(12)   NOT NULL,
    rolled_back_by       NUMBER(19),
    close_execution_id   NUMBER(19)     NOT NULL,
    created_at           TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_cashflow_posting PRIMARY KEY (cashflow_posting_id),
    CONSTRAINT fk_cashflow_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (portfolio_id),
    CONSTRAINT fk_cashflow_schedule FOREIGN KEY (bond_id, coupon_seq) REFERENCES bond_coupon_schedule (bond_id, coupon_seq),
    CONSTRAINT fk_cashflow_close FOREIGN KEY (close_execution_id) REFERENCES close_execution (close_execution_id),
    CONSTRAINT fk_cashflow_rollback FOREIGN KEY (rolled_back_by) REFERENCES close_execution (close_execution_id),
    CONSTRAINT ck_cashflow_event CHECK (event_type IN ('COUPON', 'REDEMPTION')),
    CONSTRAINT ck_cashflow_basis CHECK (basis IN ('EXECUTION', 'SETTLEMENT')),
    -- 이표는 결제 기준만, 수량·장부 변동 없음(B5)
    CONSTRAINT ck_cashflow_coupon CHECK (
        event_type = 'REDEMPTION'
        OR (basis = 'SETTLEMENT' AND principal_amount = 0 AND quantity_delta = 0 AND book_amount_delta = 0)),
    CONSTRAINT ck_cashflow_status CHECK (
        (posting_status = 'ACTIVE' AND rolled_back_by IS NULL)
        OR (posting_status = 'ROLLED_BACK' AND rolled_back_by IS NOT NULL))
);

CREATE UNIQUE INDEX ux_cashflow_posting_active ON cashflow_posting (
    CASE WHEN posting_status = 'ACTIVE' THEN portfolio_id END,
    CASE WHEN posting_status = 'ACTIVE' THEN bond_id END,
    CASE WHEN posting_status = 'ACTIVE' THEN coupon_seq END,
    CASE WHEN posting_status = 'ACTIVE' THEN event_type END,
    CASE WHEN posting_status = 'ACTIVE' THEN basis END
);

CREATE TABLE position (
    portfolio_id       NUMBER(19)     NOT NULL,
    bond_id            NUMBER(19)     NOT NULL,
    basis              VARCHAR2(10)   NOT NULL,
    quantity           NUMBER(18,0)   NOT NULL,
    book_amount        NUMBER(18,0)   NOT NULL,
    avg_acquired_date  DATE,
    last_posting_id    NUMBER(19),
    version            NUMBER(10)     DEFAULT 0 NOT NULL,
    updated_at         TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_position PRIMARY KEY (portfolio_id, bond_id, basis),
    CONSTRAINT fk_position_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (portfolio_id),
    CONSTRAINT fk_position_bond FOREIGN KEY (bond_id) REFERENCES bond_instrument (bond_id),
    CONSTRAINT ck_position_basis CHECK (basis IN ('EXECUTION', 'SETTLEMENT')),
    -- 어느 기준도 음수 불가(I2, INV-17). 수량 0이면 장부금액도 0
    CONSTRAINT ck_position_amounts CHECK (
        quantity >= 0 AND book_amount >= 0 AND (quantity > 0 OR book_amount = 0))
);

CREATE TABLE position_day_snapshot (
    biz_date            DATE           NOT NULL,
    portfolio_id        NUMBER(19)     NOT NULL,
    bond_id             NUMBER(19)     NOT NULL,
    basis               VARCHAR2(10)   NOT NULL,
    quantity            NUMBER(18,0)   NOT NULL,
    book_amount         NUMBER(18,0)   NOT NULL,
    avg_acquired_date   DATE,
    accrued_interest    NUMBER(18,0)   NOT NULL,
    close_execution_id  NUMBER(19)     NOT NULL,
    CONSTRAINT pk_position_day_snapshot PRIMARY KEY (biz_date, portfolio_id, bond_id, basis),
    CONSTRAINT fk_snapshot_day FOREIGN KEY (biz_date) REFERENCES business_day (biz_date),
    CONSTRAINT fk_snapshot_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (portfolio_id),
    CONSTRAINT fk_snapshot_bond FOREIGN KEY (bond_id) REFERENCES bond_instrument (bond_id),
    CONSTRAINT fk_snapshot_close FOREIGN KEY (close_execution_id) REFERENCES close_execution (close_execution_id),
    CONSTRAINT ck_snapshot_basis CHECK (basis IN ('EXECUTION', 'SETTLEMENT')),
    CONSTRAINT ck_snapshot_amounts CHECK (quantity >= 0 AND book_amount >= 0 AND accrued_interest >= 0)
);

-- 공유 자원(ADR-003). 여러 포트폴리오의 마감이 같은 행을 갱신한다.
CREATE TABLE bond_holding_summary (
    bond_id         NUMBER(19)     NOT NULL,
    basis           VARCHAR2(10)   NOT NULL,
    total_quantity  NUMBER(18,0)   NOT NULL,
    version         NUMBER(10)     DEFAULT 0 NOT NULL,
    updated_at      TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_bond_holding_summary PRIMARY KEY (bond_id, basis),
    CONSTRAINT fk_holding_summary_bond FOREIGN KEY (bond_id) REFERENCES bond_instrument (bond_id),
    CONSTRAINT ck_holding_summary_basis CHECK (basis IN ('EXECUTION', 'SETTLEMENT')),
    CONSTRAINT ck_holding_summary_quantity CHECK (total_quantity >= 0)
);

-- ===================== 마감과 감사 =====================
CREATE TABLE close_portfolio_result (
    close_execution_id    NUMBER(19)     NOT NULL,
    portfolio_id          NUMBER(19)     NOT NULL,
    status                VARCHAR2(10)   NOT NULL,
    hold_reason           VARCHAR2(200),
    precheck_error_count  NUMBER(8)      DEFAULT 0 NOT NULL,
    processed_count       NUMBER(12)     DEFAULT 0 NOT NULL,
    state_hash            VARCHAR2(64),
    finished_at           TIMESTAMP,
    CONSTRAINT pk_close_portfolio_result PRIMARY KEY (close_execution_id, portfolio_id),
    CONSTRAINT fk_close_result_execution FOREIGN KEY (close_execution_id) REFERENCES close_execution (close_execution_id),
    CONSTRAINT fk_close_result_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (portfolio_id),
    CONSTRAINT ck_close_result_status CHECK (status IN ('COMPLETED', 'HELD', 'FAILED'))
);

CREATE TABLE close_step (
    close_step_id       NUMBER(19)     NOT NULL,
    close_execution_id  NUMBER(19)     NOT NULL,
    step_name           VARCHAR2(40)   NOT NULL,
    partition_key       VARCHAR2(40),
    status              VARCHAR2(12)   NOT NULL,
    processed_count     NUMBER(12)     DEFAULT 0 NOT NULL,
    last_commit_key     VARCHAR2(100),
    last_heartbeat_at   TIMESTAMP      NOT NULL,
    updated_at          TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_close_step PRIMARY KEY (close_step_id),
    CONSTRAINT fk_close_step_execution FOREIGN KEY (close_execution_id) REFERENCES close_execution (close_execution_id),
    CONSTRAINT ck_close_step_name CHECK (
        step_name IN ('PRECHECK', 'POST_TRADES', 'POST_REDEMPTION', 'POST_CASHFLOWS', 'SNAPSHOT')),
    CONSTRAINT ck_close_step_status CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED'))
);

CREATE TABLE precheck_error (
    precheck_error_id   NUMBER(19)     NOT NULL,
    close_execution_id  NUMBER(19)     NOT NULL,
    portfolio_id        NUMBER(19)     NOT NULL,
    trade_id            NUMBER(19),
    rule_name           VARCHAR2(40)   NOT NULL,
    detail              VARCHAR2(500),
    resolved_at         TIMESTAMP,
    detected_at         TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_precheck_error PRIMARY KEY (precheck_error_id),
    CONSTRAINT fk_precheck_execution FOREIGN KEY (close_execution_id) REFERENCES close_execution (close_execution_id),
    CONSTRAINT fk_precheck_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (portfolio_id),
    CONSTRAINT fk_precheck_trade FOREIGN KEY (trade_id) REFERENCES trade_intake (trade_id),
    CONSTRAINT ck_precheck_rule CHECK (rule_name IN (
        'SETTLEMENT_BEFORE_TRADE', 'PRICE_OUT_OF_RANGE', 'SELL_EXCEEDS_AVAILABLE',
        'BOND_MATURED', 'EXECUTION_NOT_POSTED'))
);

CREATE TABLE change_audit (
    audit_id      NUMBER(19)     NOT NULL,
    entity_type   VARCHAR2(40)   NOT NULL,
    entity_id     VARCHAR2(60)   NOT NULL,
    action        VARCHAR2(20)   NOT NULL,
    before_value  CLOB,
    after_value   CLOB,
    reason        VARCHAR2(500),
    actor         VARCHAR2(30)   NOT NULL,
    occurred_at   TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_change_audit PRIMARY KEY (audit_id),
    CONSTRAINT ck_audit_before_json CHECK (before_value IS JSON),
    CONSTRAINT ck_audit_after_json CHECK (after_value IS JSON)
);
