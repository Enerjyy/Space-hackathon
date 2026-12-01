package com.enerjy.bankService.agent.llm;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Настройки локальной LLM (ADR-1, ADR-10): Ollama в docker-compose,
 * внутренней сетью, без внешних портов. Значения по умолчанию —
 * компактная мультиязычная модель qwen2.5:7b-instruct (решение §8).
 */
@Getter
@Setter
@ConfigurationProperties("llm")
public class LlmProperties {

    /** База Ollama API (внутреннее имя сервиса docker-compose). */
    private String baseUrl = "http://ollama:11434";

    /** Тег модели. qwen2.5:7b-instruct — компактная, мультиязычная (русский), q4_K_M ~4.7 GB. */
    private String model = "qwen2.5:7b-instruct";

    /** Таймаут одного обращения к модели. */
    private Duration timeout = Duration.ofSeconds(60);

    /** false = слой LLM отключён: агент честно отвечает о недоступности, ничего не выдумывая. */
    private boolean enabled = true;
}
