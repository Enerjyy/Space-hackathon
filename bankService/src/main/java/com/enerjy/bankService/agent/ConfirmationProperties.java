package com.enerjy.bankService.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Настройки подтверждения платежа (ADR-6).
 * TTL молчания: сколько ждём явного «да» после запроса подтверждения.
 * Молчание дольше TTL -> SILENT_TIMEOUT -> платёж НЕ уходит (инвариант 1).
 * Профиль demo переопределяет TTL на 60 секунд (application-demo.properties).
 */
@ConfigurationProperties(prefix = "payment.confirmation")
public class ConfirmationProperties {

    /** Сколько ждать явного «да» (ISO-8601, по умолчанию 5 минут). */
    private Duration ttl = Duration.ofMinutes(5);

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }
}
