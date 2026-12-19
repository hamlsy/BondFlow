package dev.bondflow.app.audit;

import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import dev.bondflow.app.config.BondFlowProperties;
import tools.jackson.databind.json.JsonMapper;

/** CHANGE_AUDIT 기록. 호출한 업무 트랜잭션 안에서 함께 커밋된다. */
@Component
public class AuditWriter {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final String actor;

    public AuditWriter(JdbcTemplate jdbc, JsonMapper json, BondFlowProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.actor = properties.actor();
    }

    public void write(String entityType, String entityId, String action,
                      Map<String, ?> before, Map<String, ?> after, String reason) {
        jdbc.update("""
                INSERT INTO change_audit
                    (audit_id, entity_type, entity_id, action, before_value, after_value, reason, actor, occurred_at)
                VALUES (change_audit_seq.NEXTVAL, ?, ?, ?, ?, ?, ?, ?, CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS TIMESTAMP))""",
                entityType, entityId, action, toJson(before), toJson(after), reason, actor);
    }

    private String toJson(Map<String, ?> value) {
        return value == null ? null : json.writeValueAsString(value);
    }
}
