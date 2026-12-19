package dev.bondflow.app.config;

/** DB 서버 시간대와 무관하게 서울 시각을 저장하는 SQL 식. */
public final class DbTime {

    public static final String NOW = "CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS TIMESTAMP)";

    private DbTime() {
    }
}
