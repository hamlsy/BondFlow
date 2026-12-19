-- 0주차 기준선. Flyway가 Oracle Free에 적용되는지만 확인한다.
-- 핵심판 스키마는 1주차에 승인을 받은 뒤 V2부터 추가한다.
CREATE TABLE schema_baseline_check (
    checked_at TIMESTAMP DEFAULT SYSTIMESTAMP NOT NULL
);
