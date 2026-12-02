// :mockBank — отдельный HTTP-сервис мок-банка (MOCK_BANK_PLAN §3.2).
// Standalone Spring Boot, порт 8100, Flyway, БД mockbank.
plugins {
	java
	id("org.springframework.boot")
}

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

dependencies {
	implementation(project(":shared"))
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.springframework.boot:spring-boot-starter-jdbc")
	implementation("org.springframework.boot:spring-boot-flyway")
	implementation("org.flywaydb:flyway-core")
	runtimeOnly("org.flywaydb:flyway-database-postgresql")
	runtimeOnly("org.postgresql:postgresql")
	compileOnly("org.projectlombok:lombok")
	annotationProcessor("org.projectlombok:lombok")

	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("io.zonky.test:embedded-postgres:2.1.0")
	testRuntimeOnly("io.zonky.test.postgres:embedded-postgres-binaries-darwin-amd64:16.16.0")
	testRuntimeOnly("io.zonky.test.postgres:embedded-postgres-binaries-linux-amd64:16.16.0")
	testCompileOnly("org.projectlombok:lombok")
	testAnnotationProcessor("org.projectlombok:lombok")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
	useJUnitPlatform()
}