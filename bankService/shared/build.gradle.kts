// :shared — общий доменный код мок-банка и bankService (MOCK_BANK_PLAN §3.1).
// Пакет сохраняется com.enerjy.bankService.bank, чтобы импорты в bankService не менялись.
plugins {
	`java-library`
}

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

dependencies {
	// Jackson 3 (tools.jackson) — основной маппер Boot 4.
	api("tools.jackson.core:jackson-databind")
	// networknt json-schema-validator тянет Jackson 2 (com.fasterxml) — нужен
	// для @JsonInclude и ObjectMapper в ContractValidator.
	api("com.networknt:json-schema-validator:1.5.8")

	testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
	useJUnitPlatform()
}

// Stage 4 (ADR-15): детерминированная генерация ×10-набора в bank-api/generated.
// Запуск: ./gradlew :shared:generateBankApiData
tasks.register<JavaExec>("generateBankApiData") {
	group = "application"
	description = "Сгенерировать bank-api/generated (seed 0xBA2C2026L)"
	mainClass.set("com.enerjy.bankService.bank.api.BankApiDataGenerator")
	classpath = sourceSets["main"].runtimeClasspath
	args(rootProject.file("../bank-api").absolutePath)
}