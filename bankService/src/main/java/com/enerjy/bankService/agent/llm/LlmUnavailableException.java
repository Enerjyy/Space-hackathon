package com.enerjy.bankService.agent.llm;

/**
 * Модель недоступна (сеть, таймаут, невалидный JSON). Fallback — честный отказ,
 * не выдумывание. Причина машинно-читаемая, чтобы агент объяснял пользователю
 * конкретную проблему, а не общий сбой.
 */
public class LlmUnavailableException extends RuntimeException {

    /** Машинно-читаемая причина сбоя (для текста агенту и трейса). */
    public enum Reason {
        /** LLM не настроена (llm.enabled=false и т.п.). */
        NOT_CONFIGURED,
        /** Модель не скачана в Ollama (404 «model not found»). */
        MODEL_NOT_FOUND,
        /** Сервис Ollama не отвечает / вернул ошибку сервера. */
        SERVICE_UNAVAILABLE,
        /** Ответ не пришёл за таймаут (часто — холодный старт). */
        TIMEOUT,
        /** Ответ пришёл, но некорректен (пустой/не JSON). */
        BAD_RESPONSE
    }

    private final Reason reason;

    public LlmUnavailableException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public LlmUnavailableException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    /** Совместимость со старыми вызовами/тестами: причина — общий сбой сервиса. */
    public LlmUnavailableException(String message) {
        this(Reason.SERVICE_UNAVAILABLE, message);
    }

    public LlmUnavailableException(String message, Throwable cause) {
        this(Reason.SERVICE_UNAVAILABLE, message, cause);
    }

    public Reason reason() {
        return reason;
    }
}
