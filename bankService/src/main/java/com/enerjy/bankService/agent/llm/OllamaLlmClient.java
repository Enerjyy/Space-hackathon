package com.enerjy.bankService.agent.llm;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Реализация {@link LlmClient} поверх локального Ollama (ADR-1, ADR-10).
 * Модель живёт во внутренней сети docker-compose, наружу порт не публикуется.
 *
 * Гарантии:
 * - таймаут на каждый вызов (llm.timeout);
 * - любая сетевая ошибка / таймаут / невалидный JSON -> {@link LlmUnavailableException};
 * - completeJson просит у Ollama формат "json" (constrained output, вопрос §8).
 */
@Slf4j
@Component
public class OllamaLlmClient implements LlmClient {

    private final LlmProperties props;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    public OllamaLlmClient(LlmProperties props) {
        this.props = props;
    }

    @Override
    public String completeJson(String systemPrompt, String userPrompt) {
        return chat(systemPrompt, userPrompt, true);
    }

    @Override
    public String completeText(String systemPrompt, String userPrompt) {
        return chat(systemPrompt, userPrompt, false);
    }

    @Override
    public boolean isConfigured() {
        return props.isEnabled()
                && props.getBaseUrl() != null && !props.getBaseUrl().isBlank()
                && props.getModel() != null && !props.getModel().isBlank();
    }

    @Override
    public String label() {
        return "ollama:" + props.getModel();
    }

    private String chat(String systemPrompt, String userPrompt, boolean json) {
        if (!isConfigured()) {
            throw new LlmUnavailableException(LlmUnavailableException.Reason.NOT_CONFIGURED,
                    "Слой LLM отключён конфигурацией (llm.enabled=false)");
        }
        Map<String, Object> body = Map.of(
                "model", props.getModel(),
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)),
                "stream", false,
                // constrained JSON-вывод: модель физически не может ответить вне JSON (вопрос §8)
                "format", json ? "json" : "text",
                "options", Map.of("temperature", 0.1));
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(URI.create(props.getBaseUrl() + "/api/chat"))
                    .header("Content-Type", "application/json")
                    .timeout(props.getTimeout())
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
        } catch (Exception e) {
            throw new LlmUnavailableException(LlmUnavailableException.Reason.SERVICE_UNAVAILABLE,
                    "Не удалось собрать запрос к модели: " + e.getMessage(), e);
        }
        java.net.http.HttpResponse<String> response;
        String responseBody;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
            responseBody = response.body();
        } catch (java.net.http.HttpTimeoutException e) {
            throw new LlmUnavailableException(LlmUnavailableException.Reason.TIMEOUT,
                    "Модель не ответила за " + props.getTimeout(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmUnavailableException(LlmUnavailableException.Reason.SERVICE_UNAVAILABLE,
                    "Вызов модели прерван", e);
        } catch (Exception e) {
            throw new LlmUnavailableException(LlmUnavailableException.Reason.SERVICE_UNAVAILABLE,
                    "Модель недоступна: " + e.getMessage(), e);
        }
        // Не-2xx — конкретная причина (модель не скачана / сервис сломан), не «пустой ответ».
        if (response.statusCode() >= 400) {
            throw new LlmUnavailableException(
                    response.statusCode() == 404
                            ? LlmUnavailableException.Reason.MODEL_NOT_FOUND
                            : LlmUnavailableException.Reason.SERVICE_UNAVAILABLE,
                    "Ollama вернула HTTP " + response.statusCode() + ": " + responseBody);
        }
        try {
            Map<?, ?> parsed = mapper.readValue(responseBody, Map.class);
            Object content = parsed.get("message") instanceof Map<?, ?> msg
                    ? msg.get("content") : null;
            if (content == null || String.valueOf(content).isBlank()) {
                throw new LlmUnavailableException(LlmUnavailableException.Reason.BAD_RESPONSE,
                        "Пустой ответ модели");
            }
            return String.valueOf(content);
        } catch (LlmUnavailableException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmUnavailableException(LlmUnavailableException.Reason.BAD_RESPONSE,
                    "Невалидный ответ модели: " + e.getMessage(), e);
        }
    }
}
