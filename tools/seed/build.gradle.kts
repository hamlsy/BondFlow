// 합성 데이터 생성기(H9, L절). 순수 Java + JDBC. 앱을 한 번 띄워 스키마와 영업일을 만든 뒤 실행한다.
// 예: ./gradlew :tools:seed:run --args="--trades 1000000"   (DB 없이 확인만: --dry-run)
plugins {
    application
}

dependencies {
    runtimeOnly(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    runtimeOnly("com.oracle.database.jdbc:ojdbc11")

    testImplementation(platform(libs.junit.bom))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass = "dev.bondflow.seed.SeedMain"
    applicationDefaultJvmArgs = listOf("-Xmx2g")
}

// 앱과 같은 공휴일 파일을 쓴다. 원본은 앱 모듈에 하나만 둔다.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("modules/app/src/main/resources/calendar")) {
        into("seed-calendar")
    }
}
