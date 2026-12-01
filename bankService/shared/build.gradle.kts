// :shared — общий доменный код мок-банка и bankService (MOCK_BANK_PLAN §3.1).
// Пакет сохраняется com.enerjy.bankService.bank, чтобы импорты в bankService не менялись.
plugins {
	`java-library`
}

dependencies {
	// Jackson 3 (tools.jackson) — основной маппер Boot 4.
	api("tools.jackson.core:jackson-databind")
	// networknt json-schema-validator тянет Jackson 2 (com.fasterxml) — нужен
	// для @JsonInclude и ObjectMapper в ContractValidator.
	api("com.networknt:json-schema-validator:1.5.8")
}