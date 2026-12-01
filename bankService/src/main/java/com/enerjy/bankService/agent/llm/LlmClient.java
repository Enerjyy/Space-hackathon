package com.enerjy.bankService.agent.llm;

/**
 * Единственная точка вызова модели (§3, инвариант 2). Внутри: построение промпта
 * (полный текст запроса как есть, ADR-11), вызов, парсинг, таймаут и fallback.
 * Модель НЕ вызывает API и НЕ создаёт платёж — только текст: классификация,
 * извлечение слотов и перефразирование собранных кодом формулировок.
 *
 * Реализация — {@link OllamaLlmClient} (локальная модель, ADR-1/ADR-10).
 */
public interface LlmClient {

    /**
     * Строгий режим: модель обязана вернуть JSON (Ollama format=json).
     *
     * @throws LlmUnavailableException модель недоступна / таймаут / невалидный вывод —
     *         вызывающий код обязан отработать fallback честно, без выдумывания данных
     */
    String completeJson(String systemPrompt, String userPrompt);

    /** Свободный текст (перефразирование). Те же гарантии отказа. */
    String completeText(String systemPrompt, String userPrompt);

    /** true, если слой LLM настроен (base-url + модель). */
    boolean isConfigured();

    /** Идентификация для трейса (origin вида llm:nlu). */
    String label();
}
