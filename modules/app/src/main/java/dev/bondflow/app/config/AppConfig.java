package dev.bondflow.app.config;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({BondFlowProperties.class, CloseProperties.class})
public class AppConfig {

    /** DB TIMESTAMP(시간대 없음)를 API의 date-time으로 바꿀 때 쓰는 시간대. */
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    @Bean
    Clock clock() {
        return Clock.system(ZONE);
    }
}
