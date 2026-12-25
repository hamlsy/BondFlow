// Spring Boot 앱. REST API, MyBatis 매퍼, Spring Batch 마감 Job(2주차), Flyway 실행.
plugins {
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    testImplementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))

    implementation(project(":modules:domain"))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-batch-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-oracle")
    implementation(libs.mybatis.spring.boot.starter)
    runtimeOnly("com.oracle.database.jdbc:ojdbc11")

    testImplementation(project(":tools:seed"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-oracle-free")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Flyway 마이그레이션의 원본은 저장소 루트의 db/migration이다(backend 담당만 작성).
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("db/migration")) {
        into("db/migration")
    }
    // 대사 API가 tests/sql의 대사 SQL을 그대로 실행한다
    from(rootProject.file("tests/sql")) {
        into("reconciliation")
    }
}

tasks.named<Test>("test") {
    testLogging {
        events("failed", "skipped")
        showStandardStreams = System.getenv("CI") != null
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
