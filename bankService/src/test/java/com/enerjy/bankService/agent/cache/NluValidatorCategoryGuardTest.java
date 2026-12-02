package com.enerjy.bankService.agent.cache;

import com.enerjy.bankService.agent.Intent;
import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.LlmUnavailableException;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Детерминированный предохранитель кэша: кандидат другого ТИПА объекта
 * («операция» vs «документ» vs «баланс») не переиспользуется, даже если
 * дешёвый LLM-валидатор ошибся и сказал REUSE (кейс «дай последнюю операцию
 * альфа» → «найди последний документ альфа»).
 */
class NluValidatorCategoryGuardTest {

    /** Валидатор-«враг»: всегда REUSE(0) — предохранитель должен его переиграть. */
    private static final class AlwaysReuseLlm implements LlmClient {
        @Override
        public String completeJson(String systemPrompt, String userPrompt) {
            return "{\"verdict\":\"REUSE\",\"index\":0}";
        }

        @Override
        public String completeText(String systemPrompt, String userPrompt) {
            throw new LlmUnavailableException("не используется");
        }

        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public String label() {
            return "always-reuse";
        }
    }

    private NluCache.Candidate candidate(Intent intent) {
        return new NluCache.Candidate(intent, Map.of(), "user", 0.9, "compact");
    }

    @Test
    void documentQueryIsNotReusedFromTransactionCandidate() {
        NluValidator validator = new NluValidator(new AlwaysReuseLlm(), new PromptTemplates());
        NluValidator.Verdict verdict = validator.validate("Найди последний документ Альфа",
                List.of(candidate(Intent.SEARCH_TXNS)));
        assertEquals(NluValidator.Verdict.Kind.DIFFERENT, verdict.kind(),
                "операция ≠ документ: кэш не должен отдать SEARCH_TXNS");
    }

    @Test
    void transactionQueryIsNotReusedFromDocumentCandidate() {
        NluValidator validator = new NluValidator(new AlwaysReuseLlm(), new PromptTemplates());
        NluValidator.Verdict verdict = validator.validate("Дай последние операции по Альфе",
                List.of(candidate(Intent.DOCUMENT_STATUS), candidate(Intent.LIST_DOCUMENTS)));
        assertEquals(NluValidator.Verdict.Kind.DIFFERENT, verdict.kind());
    }

    @Test
    void balanceQueryIsNotReusedFromTransactionCandidate() {
        NluValidator validator = new NluValidator(new AlwaysReuseLlm(), new PromptTemplates());
        NluValidator.Verdict verdict = validator.validate("Какой у меня баланс?",
                List.of(candidate(Intent.SEARCH_TXNS)));
        assertEquals(NluValidator.Verdict.Kind.DIFFERENT, verdict.kind());
    }

    @Test
    void sameCategoryCandidateIsStillReusable() {
        NluValidator validator = new NluValidator(new AlwaysReuseLlm(), new PromptTemplates());
        NluValidator.Verdict verdict = validator.validate("дай последние операции Альфа",
                List.of(candidate(Intent.SEARCH_TXNS)));
        assertTrue(verdict.isReuse(), "та же категория — предохранитель не мешает REUSE");
    }

    @Test
    void categoryConflictsMatrix() {
        assertTrue(NluValidator.categoryConflicts(Intent.SEARCH_TXNS, "найди документ альфа"));
        assertTrue(NluValidator.categoryConflicts(Intent.DOCUMENT_STATUS, "последние операции"));
        assertTrue(NluValidator.categoryConflicts(Intent.BALANCE, "операции альфа"));
        assertTrue(NluValidator.categoryConflicts(Intent.BALANCE, "документы альфа"));
        assertTrue(NluValidator.categoryConflicts(Intent.LIST_DOCUMENTS, "баланс"));
        // нейтральный текст — не конфликт
        assertTrue(!NluValidator.categoryConflicts(Intent.SEARCH_TXNS, "что было у ромашки"));
        // «ё» сворачивается
        assertTrue(NluValidator.categoryConflicts(Intent.SEARCH_TXNS, "документ жёстко нужен"));
    }
}
