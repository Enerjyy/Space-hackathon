package com.enerjy.bankService.mockbank;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Мок-банк как отдельный HTTP-сервис (MOCK_BANK_PLAN, ADR-3 Wave 5).
 * REST по контрактам contracts/ops/*, персистентное состояние в БД mockbank,
 * режимы сбоев + latency + админ-API. bankService ходит сюда по сети через
 * HttpClientBankAdapter (реальный банк = тот же клиент с другим base-url).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MockBankApplication {

	public static void main(String[] args) {
		SpringApplication.run(MockBankApplication.class, args);
	}

}