package dev.bondflow.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

/**
 * 0주차 완료 기준 확인: Oracle Free 컨테이너에서 앱 컨텍스트가 뜨고 Flyway 기준선이 적용된다.
 * Docker가 없는 환경에서는 건너뛴다. CI(ubuntu)에서는 항상 실행된다.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class OracleSmokeTest {

    /** docker-compose.yml과 같은 이미지 태그를 쓴다. 바꿀 때는 두 곳을 함께 바꾼다. */
    static final String ORACLE_IMAGE = "gvenzl/oracle-free:23.26.4-faststart";

    @Container
    @ServiceConnection
    static OracleContainer oracle = new OracleContainer(ORACLE_IMAGE)
            // CI 러너에서 첫 기동이 느릴 수 있어 넉넉히 둔다. 실패 원인은 컨테이너 로그로 본다.
            .withStartupTimeout(Duration.ofMinutes(10))
            .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("oracle-container")));

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void connectsToOracleFree() {
        String banner = jdbc.queryForObject("SELECT banner_full FROM v$version", String.class);
        assertThat(banner).contains("Oracle");
    }

    @Test
    void appliesFlywayBaseline() {
        Integer applied = jdbc.queryForObject(
                "SELECT COUNT(*) FROM \"flyway_schema_history\" WHERE \"version\" = '1' AND \"success\" = 1",
                Integer.class);
        assertThat(applied).isEqualTo(1);
    }
}
