// 순수 Java 21 모듈. 경과이자·단가 환산·매매손익·이표 산식과 enum, 값 객체를 둔다.
// Spring, MyBatis에 의존하지 않는다. 골든 테스트는 DB 없이 돈다.

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
