package com.enerjy.bankService.agent.llm;

/** Модель недоступна (сеть, таймаут, невалидный JSON). Fallback — честный отказ, не выдумывание. */
public class LlmUnavailableException extends RuntimeException {

    public LlmUnavailableException(String message) {
        super(message);
    }

    public LlmUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
