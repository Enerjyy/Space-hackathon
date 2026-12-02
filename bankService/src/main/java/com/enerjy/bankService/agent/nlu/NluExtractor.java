package com.enerjy.bankService.agent.nlu;

import com.enerjy.bankService.agent.Intent;
import com.enerjy.bankService.agent.IntentRequest;
import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.LlmUnavailableException;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * NLU/Extractor (§3, Wave 3): свободный текст -> IntentRequest {intent, slots,
 * confidence, rawText}. Модель ТОЛЬКО классифицирует и извлекает — что делать
 * дальше решает код оркестратора (инвариант 2).
 *
 * Гарантии (ADR-11):
 * - в промпт уходит ПОЛНЫЙ текст пользователя КАК ЕСТЬ, без масок/заглушек;
 *   защита — периметром (локальная модель, {@link LlmClient} единственная точка вызова);
 * - модель возвращает строгий JSON (constrained output);
 * - низкая confidence / невалидный вывод / недоступность модели
 *   -> intent AMBIGUOUS, уточняющий вопрос формирует код.
 */
@Slf4j
@Service
public class NluExtractor {

    /** Ключ слота-флага: модель недоступна — агент должен честно об этом сказать. */
    public static final String SLOT_LLM_UNAVAILABLE = "system.llmUnavailable";

    private static final Set<String> KNOWN_INTENTS = Set.of(
            "SEARCH_TXNS", "CREATE_PAYMENT", "CONFIRM_PAYMENT", "CANCEL_PAYMENT",
            "FORECAST", "BALANCE", "LIST_COUNTERPARTIES", "LIST_DOCUMENTS",
            "DOCUMENT_STATUS", "CREATE_DOCUMENT", "FIND_ANYTHING",
            "EXPLAIN", "SMALL_TALK", "OUT_OF_SCOPE", "AMBIGUOUS");

    private final LlmClient llm;
    private final PromptTemplates prompts;
    private final ObjectMapper mapper = new ObjectMapper();

    /** Минимальная уверенность модели; ниже — AMBIGUOUS (настраивается). */
    private final double minConfidence;

    public NluExtractor(LlmClient llm, PromptTemplates prompts,
                        @org.springframework.beans.factory.annotation.Value("${agent.nlu.min-confidence:0.6}")
                        double minConfidence) {
        this.llm = llm;
        this.prompts = prompts;
        this.minConfidence = minConfidence;
    }

    /** Результат извлечения вместе с артефактами для трейса. */
    public record NluResult(IntentRequest request, String modelOutput) {
    }

    /** Полный прогон с материалом для трейса (оркестратор пишет evidence). */
    public NluResult extractDetailed(String rawText) {
        if (!llm.isConfigured()) {
            return new NluResult(unavailable(rawText, "LLM не настроена"), null);        }
        String system = prompts.nluSystem();
        String user = prompts.fill(
                "Сегодня: {{today}}.\n"
                        + "Сообщение пользователя (как есть, без масок):\n"
                        + "{{text}}",
                Map.of("today", LocalDate.now().toString(), "text", rawText));
        String modelOutput;
        try {
            modelOutput = llm.completeJson(system, user);
        } catch (LlmUnavailableException e) {
            log.warn("NLU: модель недоступна: {}", e.getMessage());
            return new NluResult(unavailable(rawText, e.reason().name()), null);
        }
        return new NluResult(parse(modelOutput, rawText), modelOutput);
    }

    /** Короткий прогон: только IntentRequest (для ручного использования). */
    public IntentRequest extract(String rawText) {
        return extractDetailed(rawText).request();
    }

    // ==================== разбор вывода модели ====================

    /**
     * Модель периодически «додумывает» dateFrom/dateTo (например, подставляет
     * «сегодня» без упоминания даты в тексте) — для LIST_* это ломает результат.
     * Допускаем только даты, буквально присутствующие в тексте пользователя
     * (YYYY-MM-DD или DD.MM.YYYY / DD.MM.YY).
     */
    private static final java.util.regex.Pattern DATE_IN_TEXT = java.util.regex.Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}|\\d{2}\\.\\d{2}(\\.\\d{2,4})?");

    private void sanitizeDateSlots(Map<String, String> slots, String rawText) {
        boolean hasDateInText = DATE_IN_TEXT.matcher(rawText == null ? "" : rawText).find();
        if (hasDateInText) {
            return;
        }
        slots.remove("dateFrom");
        slots.remove("dateTo");
    }

    private IntentRequest parse(String modelOutput, String rawText) {
        try {
            String json = extractJson(modelOutput);
            Map<String, Object> root = mapper.readValue(json, Map.class);
            String intentRaw = String.valueOf(root.get("intent"));
            double confidence = root.get("confidence") instanceof Number n ? n.doubleValue() : 0.0;

            Map<String, String> slots = new HashMap<>();
            if (root.get("slots") instanceof Map<?, ?> rawSlots) {
                for (Map.Entry<?, ?> e : rawSlots.entrySet()) {
                    String slot = String.valueOf(e.getKey());
                    // ADR-17: searchVariants приходит массивом строк — склеиваем
                    // переводами строк в один строковый слот (так он едет и через кэш).
                    if (e.getValue() instanceof List<?> list) {
                        String joined = list.stream()
                                .filter(java.util.Objects::nonNull)
                                .map(String::valueOf)
                                .map(String::trim)
                                .filter(s -> !s.isEmpty())
                                .collect(java.util.stream.Collectors.joining("\n"));
                        if (!joined.isEmpty()) {
                            slots.put(slot, joined);
                        }
                    } else if (e.getValue() != null && !String.valueOf(e.getValue()).isBlank()) {
                        slots.put(slot, String.valueOf(e.getValue()));
                    }
                }
            }

            if (!KNOWN_INTENTS.contains(intentRaw) || confidence < minConfidence) {
                log.info("NLU: невалидный intent '{}' или низкая confidence {} -> AMBIGUOUS", intentRaw, confidence);
                return ambiguous(rawText);
            }
            sanitizeDateSlots(slots, rawText);
            return new IntentRequest(Intent.valueOf(intentRaw), slots, confidence, rawText);
        } catch (Exception e) {
            log.warn("NLU: невалидный вывод модели -> AMBIGUOUS: {}", e.getMessage());
            return ambiguous(rawText);
        }
    }

    /** Вырезать JSON из ответа (на случай обрамляющего текста). */
    private String extractJson(String output) {
        int start = output.indexOf('{');
        int end = output.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("JSON в ответе модели не найден");
        }
        return output.substring(start, end + 1);
    }

    private IntentRequest ambiguous(String rawText) {
        return new IntentRequest(Intent.AMBIGUOUS, new LinkedHashMap<>(), 0.0, rawText);
    }

    private IntentRequest unavailable(String rawText, String reason) {
        Map<String, String> slots = new LinkedHashMap<>();
        slots.put(SLOT_LLM_UNAVAILABLE, "true:" + reason);
        return new IntentRequest(Intent.AMBIGUOUS, slots, 0.0, rawText);
    }

    /** Порог уверенности (для тестов). */
    public double minConfidence() {
        return minConfidence;
    }
}