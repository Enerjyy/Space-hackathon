package com.enerjy.bankService.agent;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Включает @Scheduled-джобы (ADR-6: TTL-джоба молчания).
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
