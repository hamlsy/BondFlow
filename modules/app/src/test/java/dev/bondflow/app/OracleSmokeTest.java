package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 0주차 완료 기준 확인: Oracle Free 컨테이너에서 앱 컨텍스트가 뜨고 Flyway 마이그레이션이 적용된다.
 * 컨테이너와 Spring 컨텍스트는 {@link OracleIntegrationTestBase}의 싱글턴을 함께 쓴다(CI에서 Oracle 컨테이너 1개).
 * Docker가 없는 환경에서는 건너뛴다. CI(ubuntu)에서는 항상 실행된다.
 */
class OracleSmokeTest extends OracleIntegrationTestBase {

    /**
     * docker-compose.yml과 같은 이미지 태그를 쓴다. 바꿀 때는 두 곳을 함께 바꾼다.
     * 컴파일 타임 상수라 베이스 클래스의 static 초기화에서 참조해도 클래스 초기화 순환이 생기지 않는다.
     */
    static final String ORACLE_IMAGE = "gvenzl/oracle-free:23.26.4-faststart";

    @Test
    void connectsToOracleFree() {
        String banner = jdbc.queryForObject("SELECT banner_full FROM v$version", String.class);
        assertThat(banner).contains("Oracle");
    }

    @Test
    void appliesFlywayMigrations() {
        // V1(기준선)과 V2(핵심 스키마)가 모두 성공으로 기록되어 있어야 한다. 뒤 버전이 늘어도 이 검사는 유지된다.
        Integer applied = jdbc.queryForObject(
                "SELECT COUNT(*) FROM \"flyway_schema_history\" WHERE \"version\" IN ('1', '2') AND \"success\" = 1",
                Integer.class);
        assertThat(applied).isEqualTo(2);
    }
}
