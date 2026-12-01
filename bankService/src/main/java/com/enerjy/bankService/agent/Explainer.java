package com.enerjy.bankService.agent;

import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.LlmUnavailableException;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import com.enerjy.bankService.trace.FactSource;
import com.enerjy.bankService.trace.TraceService;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Explainer (Wave 3, §3): ответ на «почему ты так решил?» собирается
 * ДЕТЕРМИНИРОВАННО из trace_evidence — факты API_FACT / USER_INPUT,
 * допущения ASSUMPTION / LLM_INFERENCE и применённые правила (origin rule:*).
 * Модель ТОЛЬКО перефразирует уже собранный текст (полный текст как есть,
 * ADR-11), факты не генерирует; при недоступности модели возвращается
 * детерминированный текст без перефразирования.
 */
@Slf4j
public class Explainer {

    private final TraceService trace;
    private final LlmClient llm;
    private final PromptTemplates prompts;

    public Explainer(TraceService trace, LlmClient llm, PromptTemplates prompts) {
        this.trace = trace;
        this.llm = llm;
        this.prompts = prompts;
    }

    /** Собрать разбор решений сессии. */
    public String explain(UUID sessionId) {
        List<TraceService.StepRow> steps = trace.stepsBySession(sessionId);
        List<TraceService.EvidenceRow> evidence = trace.evidenceBySession(sessionId);
        Map<Long, List<TraceService.EvidenceRow>> byStep = evidence.stream()
                .collect(Collectors.groupingBy(TraceService.EvidenceRow::stepId));

        StringBuilder sb = new StringBuilder(
                "Разбор моих решений — только записанные факты, ничего не додумано:\n");
        for (TraceService.StepRow step : steps) {
            sb.append("Шаг ").append(step.seq()).append(" [")
                    .append(step.intent()).append(" / ").append(step.stepType())
                    .append(" / ").append(step.status()).append("]\n");
            List<TraceService.EvidenceRow> rows = byStep.getOrDefault(step.id(), List.of());
            for (TraceService.EvidenceRow row : rows) {
                sb.append("  • ").append(label(row.source())).append(": ")
                        .append(row.field()).append(" = ").append(row.value());
                if (row.origin() != null && !row.origin().isBlank()) {
                    sb.append(" (источник: ").append(row.origin()).append(')');
                }
                sb.append('\n');
            }
            if (rows.isEmpty()) {
                sb.append("  • записанных фактов нет\n");
            }
        }
        long apiFacts = evidence.stream().filter(e -> e.source() == FactSource.API_FACT).count();
        long userInputs = evidence.stream().filter(e -> e.source() == FactSource.USER_INPUT).count();
        long assumptions = evidence.stream().filter(e -> e.source() == FactSource.ASSUMPTION).count();
        long inferences = evidence.stream().filter(e -> e.source() == FactSource.LLM_INFERENCE).count();
        sb.append("Итого: фактов «банка» — ").append(apiFacts)
                .append(", ваших данных — ").append(userInputs)
                .append(", моих допущений — ").append(assumptions)
                .append(", выводов модели — ").append(inferences).append(".\n");

        return paraphrase(sb.toString(), sessionId);
    }

    /** Перефразирование: модель видит полный текст как есть (ADR-11); факты не генерирует. */
    private String paraphrase(String deterministic, UUID sessionId) {
        if (llm == null || !llm.isConfigured()) {
            return deterministic;
        }
        try {
            String system = prompts.explainSystem();
            String user = prompts.fill("Собранный кодом разбор:\n{{text}}",
                    Map.of("text", deterministic));
            String rephrased = llm.completeText(system, user);
            log.info("Explainer: разбор перефразирован моделью (сессия {})", sessionId);
            return rephrased.trim();
        } catch (LlmUnavailableException e) {
            log.warn("Explainer: модель недоступна, возвращаю детерминированный разбор: {}", e.getMessage());
            return deterministic;
        }
    }

    private String label(FactSource source) {
        return switch (source) {
            case API_FACT -> "факт «банка» (API_FACT)";
            case USER_INPUT -> "ваши данные (USER_INPUT)";
            case ASSUMPTION -> "моё допущение (ASSUMPTION)";
            case LLM_INFERENCE -> "вывод модели (LLM_INFERENCE)";
            case CACHE_HIT -> "кэш NLU (CACHE_HIT)";
        };
    }
}
