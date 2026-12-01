package com.enerjy.bankService.agent.llm;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Загрузчик шаблонов промптов из resources/prompts/*.md (§3).
 * В шаблоны подставляется полный текст запроса как есть (ADR-11) —
 * маскирование отменено, защита обеспечивается периметром (локальная LLM).
 */
@Slf4j
@Component
public class PromptTemplates {

    private final Map<String, String> cache = new ConcurrentHashMap<>();

    /** Системный промпт NLU/Extractor. */
    public String nluSystem() {
        return load("nlu-system.md");
    }

    /** Системный промпт перефразирования объяснения («почему?»). */
    public String explainSystem() {
        return load("explain-system.md");
    }

    /** Системный промпт оформления прогноза (ADR-7: цифры считает код). */
    public String forecastSystem() {
        return load("forecast-system.md");
    }

    /** Системный промпт LLM-валидатора кэша (Stage 3, шаг 6; CACHE_PLAN §3). */
    public String cacheValidatorSystem() {
        return load("cache-validator-system.md");
    }

    /** Подстановка плейсхолдеров {{key}} НЕ-банковскими значениями (даты, инструкции). */
    public String fill(String template, Map<String, String> values) {
        String result = template;
        for (Map.Entry<String, String> e : values.entrySet()) {
            result = result.replace("{{" + e.getKey() + "}}", e.getValue());
        }
        return result;
    }

    private String load(String name) {
        return cache.computeIfAbsent(name, n -> {
            try {
                return new String(new ClassPathResource("prompts/" + n).getInputStream().readAllBytes(),
                        StandardCharsets.UTF_8);
            } catch (Exception e) {
                log.error("Промпт prompts/{} не найден — NLU недоступен", n);
                throw new IllegalStateException("Отсутствует промпт " + n, e);
            }
        });
    }
}
