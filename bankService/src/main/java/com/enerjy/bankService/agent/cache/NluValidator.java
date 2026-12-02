package com.enerjy.bankService.agent.cache;

import com.enerjy.bankService.agent.Intent;
import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.LlmUnavailableException;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * LLM-валидатор кэша (Wave 5, Stage 3; CACHE_PLAN §3 шаг 6).
 *
 * <p>Дёшево решает ОДИН вопрос: совпадает ли смысл нового запроса с одним из
 * k кандидатов из кэша. Вердикт:
 * <ul>
 *   <li>{@code REUSE(k)} — выдать кэшированный IntentRequest кандидата k;</li>
 *   <li>{@code DIFFERENT} — смысл иной, нужен полный разбор;</li>
 *   <li>{@code UNSURE} — не уверен, безопасный fallback: полный разбор.</li>
 * </ul>
 *
 * <p>Валидатор НЕ содержит исполнительной логики: он не вызывает API, не создаёт
 * и не подтверждает платежи — только сравнивает смысл (инвариант 2). Любая
 * недоступность модели / невалидный вывод -> {@code UNSURE} (безопасный fallback:
 * вызывающий код делает полный NLU-разбор, ничего не ломается).
 */
@Slf4j
@Service
public class NluValidator {

    /** Вердикт валидатора. {@code index} — индекс кандидата для REUSE, иначе -1. */
    public record Verdict(Kind kind, int index) {
        public enum Kind {
            REUSE, DIFFERENT, UNSURE
        }

        public static Verdict reuse(int index) {
            return new Verdict(Kind.REUSE, index);
        }

        public static Verdict different() {
            return new Verdict(Kind.DIFFERENT, -1);
        }

        public static Verdict unsure() {
            return new Verdict(Kind.UNSURE, -1);
        }

        public boolean isReuse() {
            return kind == Kind.REUSE && index >= 0;
        }
    }

    private final LlmClient llm;
    private final PromptTemplates prompts;
    private final ObjectMapper mapper = new ObjectMapper();

    public NluValidator(LlmClient llm, PromptTemplates prompts) {
        this.llm = llm;
        this.prompts = prompts;
    }

    /**
     * Спросить модель, совпадает ли {@code rawText} с одним из кандидатов.
     * Модель недоступна / невалидный вывод -> {@link Verdict#unsure()} (fallback).
     */
    public Verdict validate(String rawText, List<NluCache.Candidate> candidates) {
        if (llm == null || !llm.isConfigured() || candidates == null || candidates.isEmpty()) {
            return Verdict.unsure();
        }
        // Детерминированный предохранитель (инвариант 2 — решает код, не модель):
        // кандидат другого ТИПА объекта («операция» vs «документ» vs «баланс»)
        // не может быть REUSE, даже если дешёвая модель ошиблась — как в случае
        // «дай последнюю операцию альфа» vs «найди последний документ альфа».
        List<NluCache.Candidate> allowed = candidates.stream()
                .filter(c -> !categoryConflicts(c.intent(), rawText))
                .toList();
        if (allowed.isEmpty()) {
            return Verdict.different();
        }
        String user = buildUserPrompt(rawText, allowed);
        String modelOutput;
        try {
            modelOutput = llm.completeJson(prompts.cacheValidatorSystem(), user);
        } catch (LlmUnavailableException e) {
            log.warn("NLU-валидатор: модель недоступна -> UNSURE (fallback на полный разбор): {}", e.getMessage());
            return Verdict.unsure();
        }
        Verdict verdict = parse(modelOutput, allowed.size());
        if (verdict.isReuse()
                && categoryConflicts(allowed.get(verdict.index()).intent(), rawText)) {
            return Verdict.different();
        }
        return verdict;
    }

    /**
     * Конфликт категории: интент кандидата относится к другому типу объекта,
     * чем названный в новом тексте. Только грубые однозначные слова — спорные
     * случаи решает модель.
     */
    static boolean categoryConflicts(Intent intent, String rawText) {
        String t = rawText == null ? "" : rawText.toLowerCase(java.util.Locale.ROOT)
                .replace('ё', 'е');
        boolean doc = t.contains("документ");
        boolean txn = t.contains("операци") || t.contains("транзакц") || t.contains("платеж");
        boolean balance = t.contains("баланс") || t.contains("остаток");
        return switch (intent) {
            case SEARCH_TXNS -> (doc && !txn) || balance;
            case LIST_DOCUMENTS, DOCUMENT_STATUS, CREATE_DOCUMENT -> (txn && !doc) || balance;
            case BALANCE -> !balance && (doc || txn);
            default -> false;
        };
    }

    private String buildUserPrompt(String rawText, List<NluCache.Candidate> candidates) {
        StringBuilder sb = new StringBuilder();
        sb.append("Новый запрос пользователя (как есть):\n").append(rawText).append("\n\n");
        sb.append("Кандидаты из кэша (").append(candidates.size()).append("):\n");
        for (int i = 0; i < candidates.size(); i++) {
            NluCache.Candidate c = candidates.get(i);
            sb.append(i).append(". intent=").append(c.intent().name());
            if (c.slots() != null && !c.slots().isEmpty()) {
                sb.append(", slots=").append(c.slots());
            }
            sb.append('\n');
        }
        sb.append("\nВердикт (строго JSON):");
        return sb.toString();
    }

    private Verdict parse(String modelOutput, int candidateCount) {
        try {
            String json = extractJson(modelOutput);
            Map<String, Object> root = mapper.readValue(json, Map.class);
            String verdictRaw = String.valueOf(root.get("verdict")).trim().toUpperCase(java.util.Locale.ROOT);
            int index = root.get("index") instanceof Number n ? n.intValue() : -1;
            return switch (verdictRaw) {
                case "REUSE" -> index >= 0 && index < candidateCount
                        ? Verdict.reuse(index)
                        : Verdict.unsure();
                case "DIFFERENT" -> Verdict.different();
                default -> Verdict.unsure();
            };
        } catch (Exception e) {
            log.warn("NLU-валидатор: невалидный вывод модели -> UNSURE: {}", e.getMessage());
            return Verdict.unsure();
        }
    }

    private String extractJson(String output) {
        int start = output.indexOf('{');
        int end = output.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("JSON в ответе валидатора не найден");
        }
        return output.substring(start, end + 1);
    }

    /** Порог confidence кандидата, ниже которого валидатор не вызывается (для тестов/конфига). */
    public boolean isConfigured() {
        return llm != null && llm.isConfigured();
    }
}