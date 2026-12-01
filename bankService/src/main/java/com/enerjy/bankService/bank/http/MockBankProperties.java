package com.enerjy.bankService.bank.http;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Настройки HTTP-клиента мок-банка (bankService, MOCK_BANK_PLAN §7.3).
 * base-url — адрес отдельного сервиса мок-банка; реальный банк = тот же клиент
 * с другим base-url + ключом (ADR-3, §9.11).
 */
@ConfigurationProperties(prefix = "mock-bank")
public class MockBankProperties {

    /** База сервиса мок-банка (внутреннее имя docker-сервиса). */
    private String baseUrl = "http://mock-bank:8100";

    /** Таймаут одного обращения к мок-банку. */
    private Duration timeout = Duration.ofSeconds(5);

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }
}