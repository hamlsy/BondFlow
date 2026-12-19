package dev.bondflow.app.config;

import java.time.LocalDate;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

/**
 * bondflow.* 설정.
 *
 * @param actor    핵심판 고정 계정 이름(인증 없음). 입력자·실행자·감사 actor로 기록한다
 * @param calendar 업무일 캘린더 초기화 범위와 공휴일 CSV
 */
@ConfigurationProperties("bondflow")
public record BondFlowProperties(String actor, Calendar calendar) {

    public record Calendar(LocalDate from, LocalDate to, Resource holidays) {
    }
}
