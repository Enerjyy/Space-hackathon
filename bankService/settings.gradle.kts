pluginManagement {
	repositories {
		// Maven Central доступен напрямую; plugins.gradle.org из этой сети недоступен
		mavenCentral()
		gradlePluginPortal()
	}
}

rootProject.name = "bankService"

// Multi-module (Wave 5, MOCK_BANK_PLAN §3):
//  :shared   — общий доменный код (DTO, Envelope, enum'ы, ContractValidator,
//              SyntheticDataGenerator, Contracts) в пакете ...bankService.bank.
//  :mockBank — отдельный HTTP-сервис мок-банка (standalone Spring Boot, порт 8100).
include(":shared")
include(":mockBank")