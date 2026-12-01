package com.enerjy.bankService.agent.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Настройки NLU-кэша (Wave 5; CACHE_PLAN §5–§6).
 *
 * <ul>
 *   <li>{@code enabled} — выключить кэш (например, для честного демо без кэша);</li>
 *   <li>{@code userTtl} — TTL записей кэша пользователя (инвариант 4);</li>
 *   <li>{@code modelVersion} — версия NLU-модели/промпта; записи с другой версией
 *       не матчатся (инвариант 3). Должна совпадать с {@code llm.model}.</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "nlu.cache")
public class NluCacheProperties {

    /** Включён ли NLU-кэш. */
    private boolean enabled = true;

    /** TTL записей кэша пользователя (демо может переопределить env). */
    private Duration userTtl = Duration.ofHours(1);

    /** Версия NLU-модели/промпта (должна совпадать с llm.model). */
    private String modelVersion = "qwen2.5:7b-instruct";

    /**
     * Порог trigram-сходства для шага 4 каскада (Stage 2, CACHE_PLAN §3).
     * Кандидаты с similarity(norm_text) ниже порога не рассматриваются.
     */
    private double similarityThreshold = 0.3;

    /** Сколько top-k кандидатов возвращает trigram-запрос (Stage 2, шаг 4). */
    private int topK = 3;

    /**
     * Включён ли LLM-валидатор (Stage 3, шаг 6). Если false или модель недоступна —
     * безопасный fallback: полный NLU-разбор (инвариант: ничего не ломается).
     */
    private boolean validatorEnabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Duration getUserTtl() {
        return userTtl;
    }

    public void setUserTtl(Duration userTtl) {
        this.userTtl = userTtl;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public void setModelVersion(String modelVersion) {
        this.modelVersion = modelVersion;
    }

    public double getSimilarityThreshold() {
        return similarityThreshold;
    }

    public void setSimilarityThreshold(double similarityThreshold) {
        this.similarityThreshold = similarityThreshold;
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        this.topK = topK;
    }

    public boolean isValidatorEnabled() {
        return validatorEnabled;
    }

    public void setValidatorEnabled(boolean validatorEnabled) {
        this.validatorEnabled = validatorEnabled;
    }
}