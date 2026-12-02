plugins {
	java
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "com.enerjy"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

repositories {
	mavenCentral()
}

// Общий BOM, репозитории и версия для всех модулей (shared/mockBank).
subprojects {
	version = "0.0.1-SNAPSHOT"
	repositories {
		mavenCentral()
	}
	apply(plugin = "io.spring.dependency-management")
	dependencyManagement {
		imports {
			mavenBom("org.springframework.boot:spring-boot-dependencies:4.2.0")
		}
	}
}

dependencies {
	implementation(project(":shared"))
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	// Код чата использует Jackson 2 (com.fasterxml) — модуль java.time на classpath
	implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
	implementation("org.springframework.boot:spring-boot-flyway")
	implementation("org.flywaydb:flyway-core")
	runtimeOnly("org.flywaydb:flyway-database-postgresql")
	implementation("com.networknt:json-schema-validator:1.5.8")
	compileOnly("org.projectlombok:lombok")
	runtimeOnly("org.postgresql:postgresql")
	annotationProcessor("org.projectlombok:lombok")

	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	testRuntimeOnly("com.h2database:h2")
	testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.3"))
	testImplementation("org.testcontainers:testcontainers")
	testImplementation("org.testcontainers:junit-jupiter")
	testImplementation("org.testcontainers:postgresql")

	// Embedded PostgreSQL 16 для тестов Wave 2 без Docker: процесс поднимается
	// внутри JVM, бинарники подтягиваются платформо-специфичными артефактами
	// (локально darwin, в CI linux). Docker на демо-машине не требуется.
	testImplementation("io.zonky.test:embedded-postgres:2.1.0")
	testRuntimeOnly("io.zonky.test.postgres:embedded-postgres-binaries-darwin-amd64:16.16.0")
	testRuntimeOnly("io.zonky.test.postgres:embedded-postgres-binaries-linux-amd64:16.16.0")
	testCompileOnly("org.projectlombok:lombok")
	testAnnotationProcessor("org.projectlombok:lombok")
}

tasks.withType<Test> {
	useJUnitPlatform()
}