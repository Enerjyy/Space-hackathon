package com.enerjy.bankService.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Политика ретраев оркестратора (§6): 1 retry с backoff, затем вежливый отказ.
 * Для тестов/демо backoff уменьшается конфигурацией.
 */
@ConfigurationProperties(prefix = "agent.retry")
public class RetryProperties {

    /** Пауза перед повторной попыткой (ADR: 1 retry с backoff). */
    private Duration backoff = Duration.ofMillis(250);

    public Duration getBackoff() {
        return backoff;
    }

    public void setBackoff(Duration backoff) {
        this.backoff = backoff;
    }
}
