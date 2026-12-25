-- 감사 사유는 API가 500자까지 받는다. 한글도 500자를 저장하도록 길이 기준을 문자로 바꾼다 (K5, 2026-12-22 승인)
ALTER TABLE change_audit MODIFY (reason VARCHAR2(500 CHAR));
