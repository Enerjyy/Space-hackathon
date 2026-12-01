package com.enerjy.bankService.agent;

import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.LlmUnavailableException;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import com.enerjy.bankService.agent.nlu.NluExtractor;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 3: fallback NLU. Невалидный вывод модели, низкая confidence
 * или недоступность модели -> intent AMBIGUOUS; решение о действии
 * принимает код, модель ничего не решает (инвариант 2).
 */
class NluFallbackTest {

    /** Подменный LlmClient: возвращает заранее заданный ответ. */
    private static LlmClient fake(String response) {
        return new LlmClient() {
            @Override
            public String completeJson(String system, String user) {
                if (response == null) {
                    throw new LlmUnavailableException("модель недоступна (тест)");
                }
                return response;
            }

            @Override
            public String completeText(String system, String user) {
                return completeJson(system, user);
            }

            @Override
            public boolean isConfigured() {
                return response != null;
            }

            @Override
            public String label() {
                return "fake";
            }
        };
    }

    private static NluExtractor extractor(LlmClient llm) {
        return new NluExtractor(llm, new PromptTemplates(), 0.6);
    }

    @Test
    void garbageOutputFallsBackToAmbiguous() {
        IntentRequest r = extractor(fake("я не понял")).extract("найди транзакции ООО «Синтетика Плюс»");
        assertEquals(Intent.AMBIGUOUS, r.intent());
        assertEquals(0.0, r.confidence());
    }

    @Test
    void invalidIntentNameFallsBackToAmbiguous() {
        IntentRequest r = extractor(fake(
                "{\"intent\":\"DELETE_DATABASE\",\"confidence\":0.9,\"slots\":{}}")).extract("привет");
        assertEquals(Intent.AMBIGUOUS, r.intent());
    }

    @Test
    void lowConfidenceFallsBackToAmbiguous() {
        IntentRequest r = extractor(fake(
                "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.2,\"slots\":{}}")).extract("что-то там");
        assertEquals(Intent.AMBIGUOUS, r.intent());
    }

    @Test
    void unavailableModelProducesAmbiguousWithHonestFlag() {
        IntentRequest r = extractor(fake(null)).extract("найди транзакции");
        assertEquals(Intent.AMBIGUOUS, r.intent());
        assertTrue(r.slots().containsKey(NluExtractor.SLOT_LLM_UNAVAILABLE),
                "агент должен честно сообщить о недоступности модели, не выдумывая разбор");
    }

    @Test
    void validOutputPassesThrough_withSlotsTakenFromRawText() {
        String json = "{\"intent\":\"CREATE_PAYMENT\",\"confidence\":0.95,"
                + "\"slots\":{\"recipientUnp\":\"193000003\",\"amountMinor\":\"120,50 руб\","
                + "\"purpose\":\"Оплата по счёту\"}}";
        // ADR-11: модель видит полный текст как есть и возвращает значения слотов.
        NluExtractor ex = extractor(fake(json));
        IntentRequest r = ex.extract("заплати 193000003 на 120,50 руб, оплата по счёту");
        assertEquals(Intent.CREATE_PAYMENT, r.intent());
        assertEquals(0.95, r.confidence());
        assertEquals("193000003", r.slots().get("recipientUnp"));
        // слот хранит исходный фрагмент; минорные единицы считает код (parseLongOrNull)
        assertTrue(r.slots().get("amountMinor").contains("120,50"));
        assertEquals("Оплата по счёту", r.slots().get("purpose"));
    }

    @Test
    void jsonExtractedFromChattyOutput() {
        IntentRequest r = extractor(fake(
                "Конечно! Вот ответ: {\"intent\":\"FORECAST\",\"confidence\":0.9,\"slots\":{}}")
        ).extract("спрогнозируй денежный поток");
        assertEquals(Intent.FORECAST, r.intent());
    }

    @Test
    void minConfidenceIsConfigurable() {
        NluExtractor strict = new NluExtractor(fake(
                "{\"intent\":\"SEARCH_TXNS\",\"confidence\":0.7,\"slots\":{}}"),
                new PromptTemplates(), 0.8);
        IntentRequest r = strict.extract("найди всё");
        assertEquals(Intent.AMBIGUOUS, r.intent());
        assertTrue(r.rawText().contains("найди всё"));
    }
}
