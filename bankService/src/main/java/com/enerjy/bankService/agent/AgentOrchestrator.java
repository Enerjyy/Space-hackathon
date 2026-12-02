package com.enerjy.bankService.agent;

import com.enerjy.bankService.bank.BankPort;
import com.enerjy.bankService.bank.CancelDraftRequest;
import com.enerjy.bankService.bank.CancelDraftResponse;
import com.enerjy.bankService.bank.ConfirmPaymentRequest;
import com.enerjy.bankService.bank.ConfirmPaymentResponse;
import com.enerjy.bankService.bank.CreateDraftRequest;
import com.enerjy.bankService.bank.DraftStatus;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.PaymentDraftDto;
import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import com.enerjy.bankService.bank.SyntheticDataGenerator;
import com.enerjy.bankService.bank.api.BalanceDto;
import com.enerjy.bankService.bank.api.BankApiPort;
import com.enerjy.bankService.bank.api.BankApiProperties;
import com.enerjy.bankService.bank.api.BankApiResult;
import com.enerjy.bankService.bank.api.ClientDto;
import com.enerjy.bankService.bank.api.CounterpartyDto;
import com.enerjy.bankService.bank.api.CreateDocumentRequest;
import com.enerjy.bankService.bank.api.DocumentDto;
import com.enerjy.bankService.bank.api.DocumentFilter;
import com.enerjy.bankService.bank.api.DocumentIdResponse;
import com.enerjy.bankService.bank.api.PatchDocumentRequest;
import com.enerjy.bankService.bank.api.SignDocumentRequest;
import com.enerjy.bankService.agent.forecast.ForecastCalculator;
import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import com.enerjy.bankService.agent.cache.CacheMetrics;
import com.enerjy.bankService.agent.cache.NluCache;
import com.enerjy.bankService.agent.cache.NluValidator;
import com.enerjy.bankService.agent.nlu.NluExtractor;
import com.enerjy.bankService.agent.nlu.NluNormalizer;
import com.enerjy.bankService.agent.search.SearchHit;
import com.enerjy.bankService.agent.search.SearchSource;
import com.enerjy.bankService.agent.search.UniversalSearchService;
import com.enerjy.bankService.bank.api.BankApiError;
import com.enerjy.bankService.trace.FactSource;
import com.enerjy.bankService.trace.StepStatus;
import com.enerjy.bankService.trace.TraceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Детерминированный конечный автомат сессии (§3, §7 карты, Wave 2).
 * Переходы управляются КОДОМ, модель подключается только как NLU (Wave 3):
 * в тестах IntentRequest подаётся hard-coded.
 *
 * Инвариант 1 проверяется ЗДЕСЬ: платёж уходит только после явного «да»
 * (payment_confirmation.state == GRANTED), «нет» и молчание -> отмена.
 * Инвариант 2: модель не вызывает API — любой вызов BankPort идёт отсюда.
 *
 * Политика ретраев (§6): 1 retry с backoff; если повтор тоже UPSTREAM_ERROR —
 * вежливый отказ, в трейсе FAILED_RETRYABLE -> FAILED_FATAL.
 */
@Slf4j
@Service
public class AgentOrchestrator {

    private final BankPort bank;
    private final BankApiPort bankApi;
    private final BankApiProperties bankApiProps;
    private final DocumentRepository documents;
    private final TraceService trace;
    private final SessionRepository sessions;
    private final PaymentRepository payments;
    private final RetryProperties retry;
    private final NluExtractor nlu;
    private final Explainer explainer;
    private final ForecastCalculator forecast;
    private final LlmClient llm;
    private final PromptTemplates prompts;
    private final NluCache cache;
    private final NluValidator validator;
    private final CacheMetrics metrics;
    private final UniversalSearchService search;
    private final SearchOfferRepository offers;
    private final ConfirmationProperties confirmationProps;

    /** Совместимый конструктор для тестов Wave 2 (без модели: intent'ы подаются hard-coded). */
    public AgentOrchestrator(BankPort bank, TraceService trace, SessionRepository sessions,
                             PaymentRepository payments, RetryProperties retry) {
        this(bank, trace, sessions, payments, retry, null, null, null, null, null, null);
    }

    /**
     * Полный конструктор Spring (Wave 3): NLU, Explainer, гибридный прогноз, кэш (Wave 5).
     * Перегрузка без валидатора/метрик (Stage 1) — для совместимости со старыми тестами.
     */
    public AgentOrchestrator(BankPort bank, TraceService trace, SessionRepository sessions,
                             PaymentRepository payments, RetryProperties retry,
                             NluExtractor nlu, LlmClient llm, PromptTemplates prompts,
                             NluCache cache) {
        this(bank, trace, sessions, payments, retry, nlu, llm, prompts, cache, null, null);
    }

    /**
     * Полный конструктор Spring (Wave 5, Stage 2–4): + LLM-валидатор и метрики кэша.
     * Новый API банка (ADR-12) подключается отдельно; в старых тестах он null.
     */
    public AgentOrchestrator(BankPort bank, TraceService trace, SessionRepository sessions,
                             PaymentRepository payments, RetryProperties retry,
                             NluExtractor nlu, LlmClient llm, PromptTemplates prompts,
                             NluCache cache, NluValidator validator, CacheMetrics metrics) {
        this(bank, null, null, null, trace, sessions, payments, retry, nlu, llm, prompts, cache,
                validator, metrics, null, null, null);
    }

    /** Совместимость со старыми тестами ADR-12/13: без нечёткого поиска (ADR-17). */
    public AgentOrchestrator(BankPort bank, BankApiPort bankApi, BankApiProperties bankApiProps,
                             DocumentRepository documents, TraceService trace,
                             SessionRepository sessions, PaymentRepository payments,
                             RetryProperties retry, NluExtractor nlu, LlmClient llm,
                             PromptTemplates prompts, NluCache cache, NluValidator validator,
                             CacheMetrics metrics) {
        this(bank, bankApi, bankApiProps, documents, trace, sessions, payments, retry, nlu, llm,
                prompts, cache, validator, metrics, null, null, null);
    }

    /**
     * Полный конструктор Spring с новым API банка (ADR-12/ADR-13) и нечётким поиском
     * (ADR-17, Этап 3): UniversalSearchService + SearchOfferRepository + TTL выбора.
     */
    @Autowired
    public AgentOrchestrator(BankPort bank, BankApiPort bankApi, BankApiProperties bankApiProps,
                             DocumentRepository documents, TraceService trace,
                             SessionRepository sessions, PaymentRepository payments,
                             RetryProperties retry, NluExtractor nlu, LlmClient llm,
                             PromptTemplates prompts, NluCache cache, NluValidator validator,
                             CacheMetrics metrics, UniversalSearchService search,
                             SearchOfferRepository offers, ConfirmationProperties confirmationProps) {
        this.bank = bank;
        this.bankApi = bankApi;
        this.bankApiProps = bankApiProps;
        this.documents = documents;
        this.trace = trace;
        this.sessions = sessions;
        this.payments = payments;
        this.retry = retry;
        this.nlu = nlu;
        this.llm = llm;
        this.prompts = prompts;
        this.cache = cache;
        this.validator = validator;
        this.metrics = metrics;
        this.search = search;
        this.offers = offers;
        this.confirmationProps = confirmationProps;
        this.explainer = new Explainer(trace, llm, prompts);
        this.forecast = new ForecastCalculator(bank);
    }

    /** Результат шага API: конверт + шаг трейса, где записан последний вызов. */
    private record CallResult<T>(Envelope<T> envelope, long stepId) {
    }

    // ==================== вход ====================

    /**
     * Обработать готовый IntentRequest (тесты Wave 2 подают hard-coded).
     * @return текст ответа агенту.
     */
    public String handle(String channel, String externalChatId, IntentRequest request) {
        return handleReply(channel, externalChatId, request).text();
    }

    /**
     * Обработать готовый IntentRequest со структурированным ответом (ADR-17):
     * текст + кнопки (канал рендерит сам, ADR-5).
     */
    public AgentReply handleReply(String channel, String externalChatId, IntentRequest request) {
        UUID sessionId = sessions.getOrCreate(channel, externalChatId);
        long userMessageId = sessions.addMessage(sessionId, "user", request.rawText(), null);
        return dispatch(sessionId, request, userMessageId);
    }

    /**
     * Обработать СВОБОДНЫЙ ТЕКСТ (Wave 3): сессия, NLU/Extractor (модель),
     * затем детерминированный автомат. Вызывается из AgentMessageHandler.
     */
    public String handleText(String channel, String externalChatId, String text) {
        return handleTextReply(channel, externalChatId, text).text();
    }

    /**
     * Обработать СВОБОДНЫЙ ТЕКСТ со структурированным ответом (ADR-17).
     * Детерминированный bypass: когда сессия ждёт выбор из кнопок поиска
     * ({@code pending_step = search.pick:<batchId>}), текст пользователя сначала
     * сверяется с предложенными вариантами (номер или название) — без модели;
     * мимо вариантов идёт обычный NLU-путь.
     */
    public AgentReply handleTextReply(String channel, String externalChatId, String text) {
        UUID sessionId = sessions.getOrCreate(channel, externalChatId);
        long userMessageId = sessions.addMessage(sessionId, "user", text, null);
        AgentReply picked = resolvePendingPick(sessionId, text, userMessageId);
        if (picked != null) {
            return dispatch(sessionId,
                    new IntentRequest(Intent.FIND_ANYTHING, Map.of(), 1.0, text), userMessageId, picked);
        }
        IntentRequest request = classify(sessionId, userMessageId, text, externalChatId);
        // Детерминированный bypass (по аналогии с «да/нет»): сессия ждёт детали
        // документа (pending_step document.details/document.counterparty) — ответ
        // пользователя продолжает сценарий CREATE_DOCUMENT, а не улетает в другой
        // интент (модель лишь извлекает слоты: сумму/контрагента/дату).
        String pendingStep = sessions.find(sessionId)
                .map(SessionRepository.SessionSnapshot::pendingStep).orElse(null);
        if (("document.details".equals(pendingStep)
                || pendingStep != null && pendingStep.startsWith("document.details:")
                || "document.counterparty".equals(pendingStep))
                && request.intent() != Intent.CREATE_DOCUMENT
                && request.intent() != Intent.CANCEL_PAYMENT) {
            Map<String, String> slots = new java.util.LinkedHashMap<>(request.slots());
            // Частичные слоты не теряются: контрагент, записанный на предыдущем
            // шаге, хранится в pending_step и подставляется, если модель его
            // в этом сообщении не увидела.
            if (pendingStep.startsWith("document.details:") && slots.keySet().stream()
                    .noneMatch(k -> k.equals("counterpartyName") || k.equals("recipientName")
                            || k.equals("counterpartyUnp") || k.equals("recipientUnp"))) {
                slots.put("counterpartyName",
                        pendingStep.substring("document.details:".length()));
            }
            request = new IntentRequest(Intent.CREATE_DOCUMENT, slots,
                    Math.max(request.confidence(), 0.6), request.rawText());
        }
        return dispatch(sessionId, request, userMessageId);
    }

    /**
     * Обработать callback-выбор из кнопок поиска (ADR-17): payload
     * {@code search.pick:<batchId>:<seq>} — путь веб-канала (/messages/callback).
     */
    public AgentReply handlePickCallback(String channel, String externalChatId, String payload) {
        UUID sessionId = sessions.getOrCreate(channel, externalChatId);
        long userMessageId = sessions.addMessage(sessionId, "user", payload, null);
        String[] parts = payload.split(":");
        UUID batchId = parts.length >= 2 ? parseUuidOrNull(parts[1]) : null;
        int seq = parts.length >= 3 ? parseSeq(parts[2]) : -1;
        AgentReply reply = onPick(sessionId, batchId, seq, userMessageId);
        sessions.addMessage(sessionId, "agent", reply.text(), null);
        return reply;
    }

    /**
     * NLU-шаг с trace-логированием. Полный каскад кэша (Wave 5; CACHE_PLAN §3):
     * <ol>
     *   <li>нормализация (код);</li>
     *   <li>точный compact в глобальном кэше (0 LLM);</li>
     *   <li>точный (user_key, compact) в кэше пользователя (0 LLM);</li>
     *   <li>trigram top-k кандидатов (0 LLM);</li>
     *   <li>детерминированная валидация слотов по user_entities (0 LLM);</li>
     *   <li>LLM-валидатор (1 дешёвый вызов) -> REUSE(k) выдаёт кэш;</li>
     *   <li>полный разбор моделью (ADR-11: сырой текст как есть) + запись по §4.</li>
     * </ol>
     * На каждом NLU-запросе инкрементируется счётчик метрик; попадание (шаги 2–6)
     * даёт +1 hit и +1 llm_calls_saved. Метрики привязываются к шагу {@code nlu.cache}.
     */
    private IntentRequest classify(UUID sessionId, long userMessageId, String text, String userKey) {
        long step = trace.startStep(sessionId, "NLU", "nlu.classify");
        if (metrics != null) {
            metrics.recordRequest();
        }
        try (TraceService.StepScope scope = trace.openStep(step)) {
            trace.recordEvidence("nlu.rawText", text, FactSource.USER_INPUT, messageOrigin(userMessageId));

            NluNormalizer.Norm norm = NluNormalizer.normalize(text);
            boolean control = NluCache.isControlPhrase(norm.compact());

            // --- Детерминированный bypass: явное «да/нет» при ожидающем
            //     подтверждении не должно зависеть от модели (инвариант 1). ---
            if (control && isAwaitingConfirmation(sessionId)) {
                String answer = norm.compact().matches("нет|no|отмена|отменить|отказ|отказываюсь")
                        ? "нет" : "да";
                trace.recordEvidence("nlu.bypass", answer, FactSource.USER_INPUT, "rule:control-phrase");
                trace.recordEvidence("intent", Intent.CONFIRM_PAYMENT.name(),
                        FactSource.USER_INPUT, "rule:control-phrase");
                trace.recordEvidence("slot.answer", answer, FactSource.USER_INPUT, messageOrigin(userMessageId));
                trace.finishStep(step, StepStatus.DONE);
                return new IntentRequest(Intent.CONFIRM_PAYMENT, Map.of("answer", answer), 1.0, text);
            }

            // --- Шаги 2–3: точный кэш (0 вызовов LLM) ---
            if (cache != null && !control) {
                Optional<NluCache.Cached> hit = cache.lookupGlobal(norm.compact());
                if (hit.isEmpty()) {
                    hit = cache.lookupUser(userKey, norm.compact());
                }
                if (hit.isPresent()) {
                    return onCacheHit(sessionId, step, userMessageId, text, hit.get(), "exact");
                }

                // --- Шаги 4–5: fuzzy-кандидаты + детерминированная валидация слотов (0 LLM) ---
                List<NluCache.Candidate> candidates = cache.findCandidates(userKey, norm.normText());
                for (NluCache.Candidate candidate : candidates) {
                    if (cache.validateSlots(userKey, candidate, norm.compact())) {
                        trace.recordEvidence("nlu.candidate", candidate.level() + ":" + candidate.compact(),
                                FactSource.CACHE_HIT, "cache:fuzzy");
                        return onCacheHit(sessionId, step, userMessageId, text,
                                cache.promoteCandidate(userKey, candidate), "fuzzy-slots");
                    }
                }

                // --- Шаг 6: LLM-валидатор (1 дешёвый вызов) ---
                if (validator != null && validator.isConfigured()
                        && cacheValidatorEnabled() && !candidates.isEmpty()) {
                    NluValidator.Verdict verdict = validator.validate(text, candidates);
                    trace.recordEvidence("nlu.validatorVerdict", verdict.kind().name(),
                            FactSource.LLM_INFERENCE, "llm:cache-validator");
                    if (verdict.isReuse()) {
                        NluCache.Candidate chosen = candidates.get(verdict.index());
                        trace.recordEvidence("nlu.candidate",
                                chosen.level() + ":" + chosen.compact(), FactSource.CACHE_HIT, "cache:validator");
                        return onCacheHit(sessionId, step, userMessageId, text,
                                cache.promoteCandidate(userKey, chosen), "validator");
                    }
                    // DIFFERENT / UNSURE -> полный разбор (шаг 7)
                }
            }

            // --- Шаг 7: полный разбор моделью (ADR-11: сырой текст как есть) ---
            NluExtractor.NluResult result = nlu.extractDetailed(text);
            if (result.modelOutput() != null) {
                trace.recordEvidence("nlu.modelOutput", result.modelOutput(),
                        FactSource.LLM_INFERENCE, "llm:nlu");
            }
            trace.recordEvidence("intent", result.request().intent().name(),
                    FactSource.LLM_INFERENCE, "llm:nlu");
            for (Map.Entry<String, String> e : result.request().slots().entrySet()) {
                // ADR-17: варианты написания — вывод модели (LLM_INFERENCE), а не слова
                // пользователя; остальные слоты берутся из текста (USER_INPUT).
                if (isModelInferenceSlot(e.getKey())) {
                    trace.recordEvidence("slot." + e.getKey(), e.getValue(),
                            FactSource.LLM_INFERENCE, "llm:nlu");
                } else {
                    trace.recordEvidence("slot." + e.getKey(), e.getValue(),
                            FactSource.USER_INPUT, messageOrigin(userMessageId));
                }
            }
            trace.recordEvidence("nlu.confidence",
                    String.valueOf(result.request().confidence()), FactSource.LLM_INFERENCE, "llm:nlu");
            trace.finishStep(step, StepStatus.DONE);

            // --- Запись результата в нужный уровень (правило §4) ---
            if (cache != null) {
                cache.storeAfterParse(userKey, norm, result.request());
            }
            writeMetricsStep(sessionId);
            return result.request();
        }
    }

    /**
     * Сессия ждёт подтверждения (платёжного или документного): pending_step
     * содержит document.sign / payment.confirm — явные «да/нет» обрабатываются
     * детерминированно, без вызова модели.
     */
    private boolean isAwaitingConfirmation(UUID sessionId) {
        return sessions.find(sessionId)
                .map(s -> s.pendingStep() != null
                        && (s.pendingStep().startsWith("document.sign")
                            || s.pendingStep().startsWith("payment.confirm")))
                .orElse(false);
    }

    /** Зафиксировать попадание кэша: evidence CACHE_HIT, метрики, шаг nlu.cache. */
    private IntentRequest onCacheHit(UUID sessionId, long step, long userMessageId, String text,
                                     NluCache.Cached cached, String how) {
        if (metrics != null) {
            metrics.recordHit();
        }
        trace.recordEvidence("nlu.cacheHit", cached.level() + ":" + how,
                FactSource.CACHE_HIT, "cache:" + cached.level());
        trace.recordEvidence("intent", cached.intent().name(),
                FactSource.CACHE_HIT, "cache:" + cached.level());
        for (Map.Entry<String, String> e : cached.slots().entrySet()) {
            if (isModelInferenceSlot(e.getKey())) {
                // ADR-17: варианты едут вместе с кэшированным IntentRequest — вывод
                // модели, переиспользованный кэшем (origin — запись кэша).
                trace.recordEvidence("slot." + e.getKey(), e.getValue(),
                        FactSource.LLM_INFERENCE, "cache:" + cached.level());
            } else {
                trace.recordEvidence("slot." + e.getKey(), e.getValue(),
                        FactSource.USER_INPUT, messageOrigin(userMessageId));
            }
        }
        trace.recordEvidence("nlu.confidence", "1.0", FactSource.CACHE_HIT, "cache:" + cached.level());
        trace.finishStep(step, StepStatus.DONE);
        writeMetricsStep(sessionId);
        return new IntentRequest(cached.intent(), cached.slots(), 1.0, text);
    }

    /** Привязать метрики кэша к шагу трейса (step_type = nlu.cache, CACHE_PLAN §7). */
    private void writeMetricsStep(UUID sessionId) {
        if (metrics == null) {
            return;
        }
        long mstep = trace.startStep(sessionId, "NLU", "nlu.cache");
        try (TraceService.StepScope scope = trace.openStep(mstep)) {
            trace.recordEvidence("cache.totalRequests", String.valueOf(metrics.totalRequests()),
                    FactSource.CACHE_HIT, "metric:cache");
            trace.recordEvidence("cache.hits", String.valueOf(metrics.hits()),
                    FactSource.CACHE_HIT, "metric:cache");
            trace.recordEvidence("cache.hitRate", String.valueOf(metrics.cacheHitRate()),
                    FactSource.CACHE_HIT, "metric:cache");
            trace.recordEvidence("cache.llmCallsSaved", String.valueOf(metrics.llmCallsSaved()),
                    FactSource.CACHE_HIT, "metric:cache");
            trace.finishStep(mstep, StepStatus.DONE);
        }
    }

    /** Включён ли LLM-валидатор (по умолчанию true; конфиг nlu.cache.validator-enabled). */
    private boolean cacheValidatorEnabled() {
        return cache == null || cache.isValidatorEnabled();
    }

    /**
     * Слоты, значение которых — вывод модели, а не дословный фрагмент текста
     * пользователя (ADR-17): searchVariants придумывает НЕ данные, а варианты
     * написания — помечаются LLM_INFERENCE, чтобы «почему?» показывал это честно.
     */
    private static boolean isModelInferenceSlot(String slot) {
        return "searchVariants".equals(slot);
    }

    /** Детерминированный автомат поверх готового intent (общий для handle/handleText). */
    private AgentReply dispatch(UUID sessionId, IntentRequest request, long userMessageId) {
        AgentReply reply;
        try {
            reply = switch (request.intent()) {
                case SEARCH_TXNS -> AgentReply.text(onSearch(sessionId, request));
                case CREATE_PAYMENT -> AgentReply.text(onCreatePayment(sessionId, request, userMessageId));
                case CONFIRM_PAYMENT -> AgentReply.text(onConfirmPayment(sessionId, request, userMessageId));
                case CANCEL_PAYMENT -> AgentReply.text(onCancelPayment(sessionId, userMessageId));
                case FORECAST -> AgentReply.text(onForecast(sessionId, request));
                case BALANCE -> AgentReply.text(onBalance(sessionId, request));
                case LIST_COUNTERPARTIES -> AgentReply.text(onCounterparties(sessionId, request));
                case LIST_DOCUMENTS -> AgentReply.text(onDocuments(sessionId, request));
                case DOCUMENT_STATUS -> AgentReply.text(onDocumentStatus(sessionId, request));
                case CREATE_DOCUMENT -> AgentReply.text(onCreateDocument(sessionId, request, userMessageId));
                case FIND_ANYTHING -> onFindAnything(sessionId, request, userMessageId);
                case AMBIGUOUS -> AgentReply.text(onAmbiguous(sessionId, request.slots()));
                case EXPLAIN -> AgentReply.text(onExplain(sessionId));
                case SMALL_TALK -> AgentReply.text(
                        "Здравствуйте! Я помогаю предпринимателю: баланс, контрагенты, "
                        + "платёжные документы и их статусы, создание документа по контрагенту. "
                        + "Есть и старые функции: поиск транзакций и прогноз. Что нужно?");
                case OUT_OF_SCOPE -> AgentReply.text(
                        "Это вне моих возможностей. Могу: показать баланс, "
                        + "справочник контрагентов, документы и их статусы, подготовить и подписать "
                        + "платёжный документ, а также найти транзакции и построить прогноз.");
            };
        } catch (Exception e) {
            log.error("Сбой оркестратора на intent {}", request.intent(), e);
            reply = AgentReply.text("Внутренняя ошибка агента, попробуйте ещё раз.");
        }
        sessions.addMessage(sessionId, "agent", reply.text(), null);
        return reply;
    }

    /** dispatch с уже готовым ответом (bypass пути): ответ тоже попадает в историю. */
    private AgentReply dispatch(UUID sessionId, IntentRequest request, long userMessageId,
                                AgentReply readyReply) {
        sessions.addMessage(sessionId, "agent", readyReply.text(), null);
        return readyReply;
    }

    // ==================== поиск транзакций ====================

    private String onSearch(UUID sessionId, IntentRequest request) {
        String accountId = slotOrDefault(request, "accountId",
                SyntheticDataGenerator.ACCOUNT_ID, sessionId, Intent.SEARCH_TXNS);
        Instant dateFrom = parseInstant(request.slots().get("dateFrom"), Instant.now().minusSeconds(30L * 86400));
        Instant dateTo = parseInstant(request.slots().get("dateTo"), Instant.now());
        SearchTransactionsRequest search = new SearchTransactionsRequest(
                accountId, dateFrom, dateTo,
                request.slots().get("query"),
                request.slots().get("counterpartyUnp"),
                request.slots().get("category"),
                0, 20);

        CallResult<SearchTransactionsResponse> result = callWithRetry(
                sessionId, Intent.SEARCH_TXNS, BankPort.OP_SEARCH,
                () -> bank.searchTransactions(search));

        Envelope<SearchTransactionsResponse> env = result.envelope();
        try (TraceService.StepScope scope = trace.openStep(result.stepId())) {
            switch (env.status()) {
                case OK -> {
                    trace.finishStep(result.stepId(), StepStatus.DONE);
                    long total = env.payload().totalElements();
                    trace.recordEvidence("search.totalElements", String.valueOf(total),
                            FactSource.API_FACT, apiOrigin(BankPort.OP_SEARCH));
                    sessions.update(sessionId, SessionState.SEARCH_PRESENTED,
                            Intent.SEARCH_TXNS.name(), null, null);
                    return formatSearchResult(env.payload());
                }
                case EMPTY -> {
                    trace.finishStep(result.stepId(), StepStatus.EMPTY);
                    sessions.update(sessionId, SessionState.AWAITING_INTENT,
                            Intent.SEARCH_TXNS.name(),
                            "Уточните период, контрагента или категорию — повторю поиск.",
                            "search.refine");
                    return "По вашему запросу ничего не найдено — это честный пустой ответ. "
                            + "Могу уточнить: расширьте период, назовите контрагента или категорию, "
                            + "и я повторю поиск.";
                }
                default -> { // UPSTREAM_ERROR после ретрая
                    trace.finishStep(result.stepId(), StepStatus.FAILED_FATAL);
                    sessions.update(sessionId, SessionState.AWAITING_INTENT,
                            Intent.SEARCH_TXNS.name(),
                            "Банк временно недоступен — попробуйте позже. Данных не выдумываю.",
                            null);
                    return "К сожалению, «банк» сейчас отвечает ошибкой (даже после повторной попытки). "
                            + "Я не буду выдумывать данные — попробуйте чуть позже.";
                }
            }
        }
    }

    private String formatSearchResult(SearchTransactionsResponse payload) {
        StringBuilder sb = new StringBuilder();
        sb.append("Нашёл ").append(payload.totalElements()).append(" транзакций. ");
        if (!payload.items().isEmpty()) {
            sb.append("Первые строки:\n");
            payload.items().stream().limit(5).forEach(t -> sb.append(
                    "• %s — %s: %s%s\n".formatted(
                            t.ts().toString().substring(0, 10),
                            t.counterpartyName(),
                            t.direction() == com.enerjy.bankService.bank.TransactionDto.Direction.IN ? "+" : "−",
                            formatMoney(t.amountMinor(), t.currency()))));
        }
        if (payload.totalElements() > payload.items().size()) {
            sb.append("… и ещё ").append(payload.totalElements() - payload.items().size()).append(" шт.");
        }
        return sb.toString();
    }

    // ==================== нечёткий поиск (ADR-17, Этап 3) ====================

    /** Лимит кнопок выбора (ADR-17): 2–8 показываем, больше — «…и ещё N». */
    static final int PICK_BUTTON_LIMIT = 8;

    /**
     * FIND_ANYTHING (ADR-17): по каждому варианту написания — поиск (Этап 2),
     * дедупликация совпадений. Ровно одно → ответ сразу (FactSource: API_FACT,
     * origin api_call:<op>:<id>); 2–8 → нумерованный список + кнопки +
     * {@code pending_step search.pick:<batchId>}; >8 → первые 8 + «…и ещё N»;
     * 0 → честное «не нашёл» + подсказка. Модель поиск не вызывает (инвариант 2):
     * она лишь дала варианты написания из текста пользователя (ADR-16).
     */
    private AgentReply onFindAnything(UUID sessionId, IntentRequest request, long userMessageId) {
        long step = trace.startStep(sessionId, Intent.FIND_ANYTHING.name(), "search.universal");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (search == null) {
                trace.finishStep(step, StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.FIND_ANYTHING.name(), null, null);
                return AgentReply.text("Поиск не подключён в этой конфигурации — данные не выдумываю.");
            }

            List<String> variants = searchVariants(request);
            trace.recordEvidence("search.variants", String.join(" | ", variants),
                    request.slots().containsKey("searchVariants")
                            || request.slots().containsKey("searchQuery")
                            ? FactSource.LLM_INFERENCE : FactSource.USER_INPUT,
                    request.slots().containsKey("searchVariants")
                            || request.slots().containsKey("searchQuery")
                            ? "llm:nlu" : messageOrigin(userMessageId));

            // Поиск по каждому варианту, дедупликация по (source, entityType, id).
            Map<String, SearchHit> merged = new LinkedHashMap<>();
            BankApiError lastError = null;
            for (String variant : variants) {
                UniversalSearchService.SearchResult result = searchVariant(variant);
                if (result.error() != null) {
                    lastError = result.error();
                }
                for (SearchHit hit : result.hits()) {
                    if (merged.putIfAbsent(hit.dedupKey(), hit) == null) {
                        String origin = hit.source() == SearchSource.BANK
                                ? apiOrigin(BankApiPort.OP_UNIVERSAL_SEARCH)
                                : "local:" + hit.entityType() + ":" + hit.id();
                        trace.recordEvidence("search.hit",
                                hit.entityType() + ":" + hit.id() + " «" + hit.title() + "»",
                                FactSource.API_FACT, origin);
                    }
                }
            }

            List<SearchHit> hits = new ArrayList<>(merged.values());
            if (hits.isEmpty()) {
                if (lastError != null) {
                    // Банк не ответил и локальных находок нет — честный отказ.
                    trace.finishStep(step, StepStatus.FAILED_FATAL);
                    sessions.update(sessionId, SessionState.AWAITING_INTENT,
                            Intent.FIND_ANYTHING.name(),
                            "Банк не ответил на поиск: " + lastError.message(), null);
                    return AgentReply.text("«Банк» не ответил на поиск по запросу «"
                            + variants.get(0) + "» (даже после повторной попытки): "
                            + lastError.message() + ". Данные не выдумываю — попробуйте позже.");
                }
                trace.finishStep(step, StepStatus.EMPTY);
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.FIND_ANYTHING.name(),
                        "Ничего не нашлось — уточните запрос.", null);
                return AgentReply.text("По запросу «" + variants.get(0) + "» ничего не нашлось "
                        + "ни среди контрагентов, ни среди документов, ни среди платежей. "
                        + "Это честный пустой ответ, выдумывать нечего. Подсказки: попробуйте "
                        + "другое написание, назовите номер документа/счёта или УНП.");
            }

            if (hits.size() == 1) {
                SearchHit hit = hits.get(0);
                trace.finishStep(step, StepStatus.DONE);
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.FIND_ANYTHING.name(), null, null);
                return AgentReply.text(describeHit(hit));
            }

            // Несколько совпадений: пакет выбора + кнопки (лимит ADR-17).
            int extra = hits.size() - PICK_BUTTON_LIMIT;
            List<SearchHit> shown = hits.subList(0, Math.min(hits.size(), PICK_BUTTON_LIMIT));
            UUID batchId = offers.insertBatch(sessionId, hits);
            trace.recordEvidence("search.offered", String.valueOf(shown.size())
                            + " из " + hits.size() + ", batch " + batchId,
                    FactSource.API_FACT, "rule:search.pick");

            StringBuilder text = new StringBuilder("Нашёл ").append(hits.size())
                    .append(" совпадений по запросу «").append(variants.get(0)).append("»:\n");
            for (int i = 0; i < shown.size(); i++) {
                text.append(i + 1).append(". ").append(shown.get(i).title())
                        .append(" — ").append(entityTypeLabel(shown.get(i).entityType())).append("\n");
            }
            if (extra > 0) {
                text.append("… и ещё ").append(extra).append(" — уточните запрос.\n");
            }
            text.append("Выберите нужное (кнопкой, номером или названием).");

            trace.finishStep(step, StepStatus.DONE);
            sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION,
                    Intent.FIND_ANYTHING.name(), text.toString().strip(),
                    "search.pick:" + batchId);
            List<AgentReply.Button> buttons = new ArrayList<>();
            for (int i = 0; i < shown.size(); i++) {
                buttons.add(new AgentReply.Button("pick-" + (i + 1), shown.get(i).title(),
                        "search.pick:" + batchId + ":" + (i + 1)));
            }
            return new AgentReply(text.toString().strip(), buttons);
        }
    }

    /**
     * Поиск по одному варианту с честным ретраем: 5xx от «банка» повторяется
     * один раз (как в {@code callApiWithRetry}), локальный поиск при этом
     * сохраняется — результат сервиса уже мержит обе стороны (Этап 2).
     */
    private UniversalSearchService.SearchResult searchVariant(String variant) {
        UniversalSearchService.SearchResult first = search.search(variant);
        if (first.bankOk() || first.error() == null || first.error().httpStatus() < 500) {
            return first;
        }
        sleepBackoff();
        UniversalSearchService.SearchResult second = search.search(variant);
        return second.bankOk() ? second : first;
    }

    /**
     * Варианты написания: слот searchQuery + searchVariants (вывод модели,
     * ADR-16 — только из текста пользователя). Без модели/без вариантов —
     * честный фолбэк: один прямой поиск по сырому тексту.
     */
    private List<String> searchVariants(IntentRequest request) {
        List<String> variants = new ArrayList<>();
        String query = firstSlot(request, "searchQuery", "query");
        if (query != null) {
            variants.add(query);
        }
        String raw = request.slots().get("searchVariants");
        if (raw != null && !raw.isBlank()) {
            for (String variant : raw.split("\n")) {
                String trimmed = variant.trim();
                if (!trimmed.isEmpty()) {
                    variants.add(trimmed);
                }
            }
        }
        if (variants.isEmpty() && request.rawText() != null && !request.rawText().isBlank()) {
            variants.add(request.rawText().trim());
        }
        // Дедупликация вариантов без учёта регистра (fold).
        Map<String, String> unique = new LinkedHashMap<>();
        for (String variant : variants) {
            if (variant.length() > 256) {
                variant = variant.substring(0, 256);
            }
            unique.putIfAbsent(foldKey(variant), variant);
        }
        return List.copyOf(unique.values());
    }

    /** Ключ дедупликации: нижний регистр, без пробелов и пунктуации. */
    private static String foldKey(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[\\s«»\"'.,()\\[\\]]+", "");
    }

    /** Русское название типа находки для списка выбора. */
    private static String entityTypeLabel(String entityType) {
        return switch (entityType) {
            case "DOCUMENT" -> "документ";
            case "DOCUMENT_DRAFT" -> "черновик документа";
            case "PAYMENT_DRAFT" -> "черновик платежа";
            case "COUNTERPARTY" -> "контрагент";
            case "CLIENT" -> "клиент";
            case "ACCOUNT" -> "счёт";
            default -> entityType.toLowerCase(Locale.ROOT);
        };
    }

    /**
     * Ответ по единственной находке (и по выбранной из кнопок) — реквизиты
     * ТОЛЬКО из полей находки (API/локальная БД), ничего не додумываем:
     * документ → статус, контрагент → реквизиты, платёж/драфт → статус.
     */
    private static String describeHit(SearchHit hit) {
        Map<String, String> f = hit.fields();
        String status = f.get("status");
        String amount = f.get("amount");
        String unp = f.get("counterpartyUnp") != null ? f.get("counterpartyUnp") : f.get("unp");
        String recipient = f.get("recipient") != null ? f.get("recipient") : f.get("counterparty");
        return switch (hit.entityType()) {
            case "DOCUMENT", "DOCUMENT_DRAFT" -> "Документ № "
                    + orElse(f.get("docNumber"), hit.title())
                    + (f.get("date") != null ? " от " + f.get("date") : "")
                    + ": статус «" + orElse(status, "неизвестен") + "»"
                    + (amount != null ? ", сумма " + amount : "")
                    + (recipient != null ? ", контрагент " + recipient : "")
                    + (unp != null ? " (УНП " + unp + ")" : "")
                    + (f.get("purpose") != null ? ", назначение: " + f.get("purpose") : "") + ".";
            case "PAYMENT_DRAFT" -> "Черновик платежа: получатель "
                    + orElse(hit.title(), "—")
                    + (unp != null ? " (УНП " + unp + ")" : "")
                    + ": статус «" + orElse(status, "неизвестен") + "»"
                    + (amount != null ? ", сумма " + amount : "")
                    + (f.get("account") != null ? ", счёт " + f.get("account") : "")
                    + (f.get("purpose") != null ? ", назначение: " + f.get("purpose") : "") + ".";
            case "COUNTERPARTY" -> "Контрагент «" + hit.title() + "»: УНП "
                    + orElse(unp, "не указан")
                    + (f.get("account") != null ? ", счёт " + f.get("account") : "")
                    + (f.get("bank") != null ? ", банк " + f.get("bank") : "")
                    + (f.get("bic") != null ? " (БИК " + f.get("bic") + ")" : "") + ".";
            case "CLIENT" -> "Клиент «" + hit.title() + "»: УНП " + orElse(unp, "не указан") + ".";
            case "ACCOUNT" -> "Счёт " + hit.id()
                    + (f.get("currency") != null ? ", валюта " + f.get("currency") : "")
                    + (f.get("balance") != null ? ", баланс " + f.get("balance") : "")
                    + (f.get("clientId") != null ? ", клиент id " + f.get("clientId") : "") + ".";
            default -> hit.title() + (f.isEmpty() ? "" : ": " + f) + ".";
        };
    }

    private static String orElse(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    // ==================== выбор из кнопок поиска (ADR-17) ====================

    /**
     * Детерминированный bypass (reply-путь): пока {@code pending_step =
     * search.pick:<batchId>}, текст пользователя, совпавший с номером или
     * названием предложенного варианта, выбирает его без вызова модели.
     * @return null, если текст не похож на выбор — идёт обычный NLU-путь.
     */
    private AgentReply resolvePendingPick(UUID sessionId, String text, long userMessageId) {
        String pendingStep = sessions.find(sessionId)
                .map(SessionRepository.SessionSnapshot::pendingStep).orElse(null);
        if (pendingStep == null || !pendingStep.startsWith("search.pick:")) {
            return null;
        }
        UUID batchId = parseUuidOrNull(pendingStep.substring("search.pick:".length()));
        if (batchId == null) {
            return null;
        }
        String choice = text == null ? "" : text.trim();
        if (choice.isEmpty()) {
            return null;
        }
        int seq = -1;
        if (choice.matches("\\d{1,2}")) {
            int number = Integer.parseInt(choice);
            if (number >= 1 && number <= PICK_BUTTON_LIMIT) {
                seq = number;
            }
        } else {
            List<SearchHit> batch = offers.findBatch(batchId);
            String folded = foldKey(choice);
            for (int i = 0; i < batch.size(); i++) {
                if (foldKey(batch.get(i).title()).equals(folded)) {
                    seq = i + 1;
                    break;
                }
            }
        }
        if (seq < 1) {
            return null; // не выбор — пусть NLU разбирает дальше
        }
        return onPick(sessionId, batchId, seq, userMessageId);
    }

    /**
     * Выбор из кнопок поиска: сессия возвращается в сценарий с выбранной
     * сущностью (документ → статус, контрагент → реквизиты, платёж/драфт →
     * статус). TTL выбора — обычный механизм подтверждений (ADR-6): истёкший
     * пакет → сессия сбрасывается, честное сообщение. Выбор пишется в
     * trace_evidence (USER_INPUT).
     */
    private AgentReply onPick(UUID sessionId, UUID batchId, int seq, long userMessageId) {
        long step = trace.startStep(sessionId, Intent.FIND_ANYTHING.name(), "search.pick");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (batchId == null || seq < 1) {
                trace.finishStep(step, StepStatus.SKIPPED_NEEDS_INPUT);
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.FIND_ANYTHING.name(), null, null);
                return AgentReply.text("Выбор не распознан — повторите поиск и выберите вариант.");
            }
            Instant created = offers.batchCreatedAt(batchId);
            if (created == null) {
                trace.finishStep(step, StepStatus.SKIPPED_NEEDS_INPUT);
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.FIND_ANYTHING.name(), null, null);
                return AgentReply.text("Предложение поиска больше не доступно — повторите запрос.");
            }
            if (created.isBefore(Instant.now().minus(pickTtl()))) {
                trace.finishStep(step, StepStatus.DONE);
                trace.recordEvidence("search.pickExpired", "batch " + batchId,
                        FactSource.USER_INPUT, messageOrigin(userMessageId));
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.FIND_ANYTHING.name(), null, null);
                return AgentReply.text("Время на выбор истекло, сессия сброшена. "
                        + "Повторите запрос — найду заново.");
            }
            Optional<SearchHit> chosen = offers.findOffer(batchId, seq);
            if (chosen.isEmpty()) {
                trace.finishStep(step, StepStatus.SKIPPED_NEEDS_INPUT);
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.FIND_ANYTHING.name(), null, null);
                return AgentReply.text("Такого варианта в предложении нет — повторите запрос.");
            }
            SearchHit hit = chosen.get();
            trace.recordEvidence("search.picked",
                    "seq " + seq + " → " + hit.entityType() + ":" + hit.id() + " «" + hit.title() + "»",
                    FactSource.USER_INPUT, messageOrigin(userMessageId));
            trace.recordEvidence("search.hit",
                    hit.entityType() + ":" + hit.id() + " «" + hit.title() + "»",
                    FactSource.API_FACT, "search_offer:" + batchId + ":" + seq);
            trace.finishStep(step, StepStatus.DONE);
            sessions.update(sessionId, SessionState.AWAITING_INTENT,
                    Intent.FIND_ANYTHING.name(), null, null);
            return AgentReply.text(describeHit(hit));
        }
    }

    /** TTL выбора из кнопок — тот же конфиг, что у подтверждений (ADR-6/ADR-17). */
    private Duration pickTtl() {
        return confirmationProps == null ? Duration.ofMinutes(5) : confirmationProps.getTtl();
    }

    private static UUID parseUuidOrNull(String raw) {
        try {
            return UUID.fromString(raw == null ? "" : raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int parseSeq(String raw) {
        try {
            return Integer.parseInt(raw == null ? "" : raw.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ==================== подготовка платежа ====================

    private String onCreatePayment(UUID sessionId, IntentRequest request, long userMessageId) {
        long step = trace.startStep(sessionId, Intent.CREATE_PAYMENT.name(), "payment.create-draft");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            String amountMinor = request.slots().get("amountMinor");
            String recipientUnp = request.slots().get("recipientUnp");
            String recipientName = request.slots().get("recipientName");
            String purpose = request.slots().get("purpose");

            if (amountMinor == null || recipientUnp == null || recipientName == null || purpose == null) {
                trace.finishStep(step, StepStatus.SKIPPED_NEEDS_INPUT);
                sessions.update(sessionId, SessionState.AWAITING_PAYMENT_DETAILS,
                        Intent.CREATE_PAYMENT.name(),
                        "Нужны детали платежа: сумма, получатель (УНП и название) и назначение.",
                        "payment.details");
                return "Чтобы подготовить платёж, мне нужны: сумма, УНП и название получателя, "
                        + "назначение платежа. Данные не додумываю — спросим явно.";
            }

            long amount = parseLongOrNull(amountMinor) == null ? -1 : parseLongOrNull(amountMinor);
            if (amount <= 0) {
                trace.finishStep(step, StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.AWAITING_PAYMENT_DETAILS,
                        Intent.CREATE_PAYMENT.name(), "Сумма платежа некорректна.", "payment.details");
                return "Сумма платежа должна быть положительным числом в минорных единицах. "
                        + "Проверьте, пожалуйста.";
            }

            String currency = request.slots().get("currency");
            boolean currencyAssumed = currency == null;
            currency = currency != null ? currency : "BYN";
            String accountId = slotOrDefault(request, "accountId",
                    SyntheticDataGenerator.ACCOUNT_ID, sessionId, Intent.CREATE_PAYMENT);

            trace.recordEvidence("amountMinor", amountMinor, FactSource.USER_INPUT,
                    messageOrigin(userMessageId));
            trace.recordEvidence("recipientUnp", recipientUnp, FactSource.USER_INPUT,
                    messageOrigin(userMessageId));
            trace.recordEvidence("recipientName", recipientName, FactSource.USER_INPUT,
                    messageOrigin(userMessageId));
            trace.recordEvidence("purpose", purpose, FactSource.USER_INPUT, messageOrigin(userMessageId));
            trace.recordEvidence("currency", currency, currencyAssumed ? FactSource.ASSUMPTION : FactSource.USER_INPUT,
                    currencyAssumed ? "rule:default" : messageOrigin(userMessageId));

            CreateDraftRequest createRequest = new CreateDraftRequest(
                    accountId, amount, currency, recipientUnp, recipientName, purpose);
            CallResult<PaymentDraftDto> result = callWithRetry(
                    sessionId, Intent.CREATE_PAYMENT, BankPort.OP_DRAFT_CREATE,
                    () -> bank.createDraft(createRequest), step);

            if (result.envelope().status() == Envelope.Status.UPSTREAM_ERROR) {
                trace.finishStep(result.stepId(), StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.CREATE_PAYMENT.name(),
                        "Банк недоступен, черновик не создан.", null);
                return "«Банк» отвечает ошибкой — черновик платежа создать не удалось "
                        + "(проверил дважды). Ничего не отправляю.";
            }

            PaymentDraftDto draft = result.envelope().payload();
            payments.insertDraft(sessionId, draft);
            UUID confirmationId = payments.insertConfirmation(UUID.fromString(draft.draftId()));
            payments.updateDraftStatus(UUID.fromString(draft.draftId()), DraftStatus.AWAITING_CONFIRMATION);

            trace.finishStep(result.stepId(), StepStatus.DONE);
            try (TraceService.StepScope draftScope = trace.openStep(result.stepId())) {
                trace.recordEvidence("draftId", draft.draftId(), FactSource.API_FACT,
                        apiOrigin(BankPort.OP_DRAFT_CREATE));
            }
            String ask = "Черновик платежа создан (draftId " + draft.draftId() + "): "
                    + formatMoney(draft.amountMinor(), draft.currency()) + " получателю "
                    + draft.recipientName() + ". Отправляем? Ответьте «да» или «нет».";
            sessions.update(sessionId, SessionState.AWAITING_CONFIRMATION, Intent.CREATE_PAYMENT.name(),
                    ask, "payment.confirm:" + draft.draftId() + ":" + confirmationId);
            return ask;
        }
    }

    // ==================== подтверждение платежа ====================

    private String onConfirmPayment(UUID sessionId, IntentRequest request, long userMessageId) {
        String answer = request.slots().getOrDefault("answer", request.rawText()).toLowerCase(Locale.ROOT);
        boolean yes = answer.startsWith("да") || answer.equals("yes");
        boolean no = answer.startsWith("нет") || answer.equals("no");
        if (!yes && !no) {
            sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION, Intent.CONFIRM_PAYMENT.name(),
                    "Ответьте, пожалуйста, однозначно: «да» — отправить, «нет» — отменить.",
                    null);
            return "Подтвердите однозначно: «да» — отправить, «нет» — отменить.";
        }

        // ADR-13: pending_step различает платёж и документ. Один автомат «да/нет/TTL».
        Optional<SessionRepository.SessionSnapshot> snapshot = sessions.find(sessionId);
        String pendingStep = snapshot.map(SessionRepository.SessionSnapshot::pendingStep).orElse(null);
        if (pendingStep != null && pendingStep.startsWith("pay.draft")) {
            // Сценарий «оплати последний документ X»: бот предложил подписать
            // найденный черновик. «да» → создание документа с реквизитами черновика
            // и вторым подтверждением подписи (инвариант 1 сохранён);
            // «нет» → честный отказ без создания.
            return onCreateDocument(sessionId, request, userMessageId);
        }
        if (pendingStep != null && pendingStep.startsWith("document.sign:")) {
            return onConfirmDocument(sessionId, pendingStep, yes, no, userMessageId);
        }

        Optional<PaymentRepository.DraftRow> draftOpt = payments.findLatestDraftBySession(sessionId);
        if (draftOpt.isEmpty()) {
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.CONFIRM_PAYMENT.name(), null, null);
            return "Активного черновика платежа нет — подтверждать нечего.";
        }
        UUID draftId = draftOpt.get().id();
        DraftStatus draftStatus = draftOpt.get().status();

        if (no) {
            return onDenied(sessionId, draftId, userMessageId);
        }
        // Инвариант 1: исполнение только при явном «да».
        return onGranted(sessionId, draftId, draftStatus, userMessageId);
    }

    /** «Да» на запрос подтверждения (или повторное «да» — идемпотентно). */
    private String onGranted(UUID sessionId, UUID draftId, DraftStatus draftStatus, long userMessageId) {
        long step = trace.startStep(sessionId, Intent.CONFIRM_PAYMENT.name(), "payment.confirm");
        try (TraceService.StepScope scope = trace.openStep(step)) {

            // Идемпотентность: повторный confirm по тому же idempotency_key
            // возвращает тот же результат, второй платёж не создаётся.
            if (draftStatus == DraftStatus.EXECUTED) {
                Optional<String> existing = payments.findPaymentId(draftId);
                trace.finishStep(step, StepStatus.DONE);
                trace.recordEvidence("payment.paymentId", existing.orElse("?"), FactSource.API_FACT,
                        "cached:" + draftId);
                sessions.update(sessionId, SessionState.EXECUTED, Intent.CONFIRM_PAYMENT.name(),
                        null, null);
                return "Этот платёж уже исполнен ранее: paymentId " + existing.orElse("?")
                        + ". Второй раз не отправляю.";
            }
            // идемпотентный ранний выход: шаг без API-вызова, поэтому скоуп шага уже тут

            Optional<PaymentRepository.ConfirmationRow> confOpt = payments.findLatestConfirmation(draftId);
            if (confOpt.isEmpty()) {
                trace.finishStep(step, StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.CONFIRM_PAYMENT.name(), null, null);
                return "Подтверждение не найдено — черновик некорректен. Создайте платёж заново.";
            }
            PaymentRepository.ConfirmationRow conf = confOpt.get();

            boolean granted;
            if (conf.state() == ConfirmationState.REQUESTED) {
                granted = payments.grant(conf.id(), userMessageId);
            } else if (conf.state() == ConfirmationState.GRANTED) {
                // «да» уже было (исполнение ранее не прошло) — идём на повторное исполнение.
                granted = true;
            } else {
                // DENIED / SILENT_TIMEOUT — инвариант 1: исполнения не будет.
                trace.finishStep(step, StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.CANCELLED, Intent.CONFIRM_PAYMENT.name(),
                        "Подтверждение уже закрыто (" + conf.state() + ").", null);
                return "Окно подтверждения уже закрыто (состояние: " + conf.state()
                        + "). Платёж не отправлялся. Создайте платёж заново.";
            }
            if (!granted) {
                // Состояние успела закрыть TTL-джоба или другое «нет».
                trace.finishStep(step, StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.CANCELLED, Intent.CONFIRM_PAYMENT.name(), null, null);
                return "Подтверждение уже закрыто другим событием — платёж не отправлялся.";
            }

            ConfirmPaymentRequest confirmRequest = new ConfirmPaymentRequest(draftId.toString(), conf.id());
            CallResult<ConfirmPaymentResponse> result = callWithRetry(
                    sessionId, Intent.CONFIRM_PAYMENT, BankPort.OP_DRAFT_CONFIRM,
                    () -> bank.confirmPayment(confirmRequest), step);

            if (result.envelope().status() != Envelope.Status.OK) {
                // 500 и после ретрая: вежливый отказ. «Да» пользователя сохранено,
                // драфт в CONFIRMED — можно повторить исполнение тем же ключом.
                payments.updateDraftStatus(draftId, DraftStatus.CONFIRMED);
                trace.finishStep(result.stepId(), StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.AWAITING_CONFIRMATION,
                        Intent.CONFIRM_PAYMENT.name(),
                        "Банк недоступен, исполнение не прошло. Ваше «да» сохранено — могу повторить.",
                        "payment.confirm:" + draftId + ":" + conf.id());
                return "«Банк» отвечает ошибкой даже после повторной попытки — платёж НЕ отправлен. "
                        + "Ваше «да» сохранено: могу исполнить платёж, когда «банк» оживёт.";
            }

            ConfirmPaymentResponse response = result.envelope().payload();
            payments.recordPaymentResult(conf.id(), response.paymentId());
            payments.updateDraftStatus(draftId, DraftStatus.EXECUTED);
            trace.finishStep(result.stepId(), StepStatus.DONE);
            try (TraceService.StepScope paymentScope = trace.openStep(result.stepId())) {
                trace.recordEvidence("payment.paymentId", response.paymentId(), FactSource.API_FACT,
                        apiOrigin(BankPort.OP_DRAFT_CONFIRM));
            }
            sessions.update(sessionId, SessionState.EXECUTED, Intent.CONFIRM_PAYMENT.name(), null, null);
            return "✅ Платёж исполнен: paymentId " + response.paymentId()
                    + ". Спасибо за явное подтверждение.";
        }
    }

    /** «Нет» на запрос подтверждения: DENIED -> отмена драфта -> CANCELLED. */
    private String onDenied(UUID sessionId, UUID draftId, long userMessageId) {
        long step = trace.startStep(sessionId, Intent.CONFIRM_PAYMENT.name(), "payment.cancel");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            payments.findLatestConfirmation(draftId)
                    .filter(c -> c.state() == ConfirmationState.REQUESTED)
                    .ifPresent(c -> payments.deny(c.id(), userMessageId));

            CallResult<CancelDraftResponse> result = callWithRetry(
                    sessionId, Intent.CANCEL_PAYMENT, BankPort.OP_DRAFT_CANCEL,
                    () -> bank.cancelDraft(new CancelDraftRequest(draftId.toString(),
                            "Пользователь отказался от платежа")), step);
            trace.finishStep(result.stepId(), result.envelope().status() == Envelope.Status.OK
                    ? StepStatus.DONE : StepStatus.FAILED_FATAL);
            trace.recordEvidence("payment.cancelled", draftId.toString(), FactSource.USER_INPUT,
                    messageOrigin(userMessageId));
            // Платёж не уходил: отменяем локально независимо от ответа «банка».
            payments.updateDraftStatus(draftId, DraftStatus.CANCELLED);
            sessions.update(sessionId, SessionState.CANCELLED, Intent.CONFIRM_PAYMENT.name(), null, null);
            return "Отменил платёж — деньги не списывались. Когда понадобится, подготовлю заново.";
        }
    }

    private String onCancelPayment(UUID sessionId, long userMessageId) {
        Optional<PaymentRepository.DraftRow> draft = payments.findLatestDraftBySession(sessionId);
        if (draft.isEmpty()
                || (draft.get().status() != DraftStatus.AWAITING_CONFIRMATION
                && draft.get().status() != DraftStatus.CONFIRMED)) {
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.CANCEL_PAYMENT.name(), null, null);
            return "Отменять нечего: активного черновика платежа нет.";
        }
        return onDenied(sessionId, draft.get().id(), userMessageId);
    }

    // ==================== новый API банка (ADR-12) ====================

    private record ApiCall<T>(BankApiResult<T> result, long stepId) {
    }

    private static final DateTimeFormatter DOC_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private String onBalance(UUID sessionId, IntentRequest request) {
        long step = trace.startStep(sessionId, Intent.BALANCE.name(), BankApiPort.OP_BALANCE);
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (bankApi == null) {
                return apiNotWired(sessionId, Intent.BALANCE, step);
            }
            long clientId = resolveClientId(request, sessionId, Intent.BALANCE);
            String requested = firstSlot(request, "accountNumber", "accountId");

            if (requested != null) {
                ApiCall<BalanceDto> call = callApiWithRetry(sessionId, Intent.BALANCE,
                        BankApiPort.OP_BALANCE, () -> bankApi.getBalance(requested), step);
                if (!call.result().isOk()) {
                    return apiFailure(sessionId, Intent.BALANCE, call, "баланс");
                }
                BalanceDto balance = call.result().value();
                trace.recordEvidence("balance." + balance.accountNumber(), balance.balance(),
                        FactSource.API_FACT, apiOrigin(BankApiPort.OP_BALANCE));
                trace.finishStep(call.stepId(), StepStatus.DONE);
                sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.BALANCE.name(), null, null);
                return "Баланс счёта " + balance.accountNumber() + ": "
                        + formatMoneyMinorString(balance.balance(), balance.currency().alphaCode()) + ".";
            }

            ApiCall<ClientDto> clientCall = callApiWithRetry(sessionId, Intent.BALANCE,
                    BankApiPort.OP_CLIENT_GET, () -> bankApi.getClient(clientId), step);
            if (!clientCall.result().isOk()) {
                return apiFailure(sessionId, Intent.BALANCE, clientCall, "клиента");
            }
            ClientDto client = clientCall.result().value();
            if (client.accounts() == null || client.accounts().isEmpty()) {
                trace.finishStep(clientCall.stepId(), StepStatus.EMPTY);
                sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.BALANCE.name(), null, null);
                return "У клиента «" + client.name() + "» нет открытых счетов — баланс показать нечего.";
            }
            StringBuilder reply = new StringBuilder("Балансы клиента «")
                    .append(client.name()).append("»:\n");
            boolean any = false;
            for (String account : client.accounts()) {
                ApiCall<BalanceDto> call = callApiWithRetry(sessionId, Intent.BALANCE,
                        BankApiPort.OP_BALANCE, () -> bankApi.getBalance(account), step);
                if (!call.result().isOk()) {
                    reply.append("• ").append(account).append(" — банк не отдал баланс: ")
                            .append(call.result().error().message()).append("\n");
                    continue;
                }
                BalanceDto balance = call.result().value();
                any = true;
                trace.recordEvidence("balance." + account, balance.balance(),
                        FactSource.API_FACT, apiOrigin(BankApiPort.OP_BALANCE));
                reply.append("• ").append(account).append(" — ")
                        .append(formatMoneyMinorString(balance.balance(),
                                balance.currency().alphaCode())).append("\n");
            }
            trace.finishStep(step, any ? StepStatus.DONE : StepStatus.EMPTY);
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.BALANCE.name(), null, null);
            return reply.toString().strip();
        }
    }

    private String onCounterparties(UUID sessionId, IntentRequest request) {
        long step = trace.startStep(sessionId, Intent.LIST_COUNTERPARTIES.name(),
                BankApiPort.OP_COUNTERPARTIES);
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (bankApi == null) {
                return apiNotWired(sessionId, Intent.LIST_COUNTERPARTIES, step);
            }
            long clientId = resolveClientId(request, sessionId, Intent.LIST_COUNTERPARTIES);
            String unp = firstSlot(request, "counterpartyUnp", "recipientUnp");
            String name = firstSlot(request, "counterpartyName", "recipientName");
            ApiCall<List<CounterpartyDto>> call = callApiWithRetry(sessionId,
                    Intent.LIST_COUNTERPARTIES, BankApiPort.OP_COUNTERPARTIES,
                    () -> bankApi.getCounterparties(clientId, unp, name), step);
            if (!call.result().isOk()) {
                return apiFailure(sessionId, Intent.LIST_COUNTERPARTIES, call, "контрагентов");
            }
            List<CounterpartyDto> list = call.result().value();
            trace.recordEvidence("counterparties.count", String.valueOf(list.size()),
                    FactSource.API_FACT, apiOrigin(BankApiPort.OP_COUNTERPARTIES));
            trace.finishStep(call.stepId(), list.isEmpty() ? StepStatus.EMPTY : StepStatus.DONE);
            sessions.update(sessionId, SessionState.AWAITING_INTENT,
                    Intent.LIST_COUNTERPARTIES.name(), null, null);
            if (list.isEmpty()) {
                return "В справочнике контрагентов клиента ничего не найдено — это честный пустой "
                        + "ответ. Данные не выдумываю.";
            }
            StringBuilder reply = new StringBuilder("Контрагенты клиента (").append(list.size()).append("):\n");
            list.stream().limit(10).forEach(cp -> reply.append("• ").append(cp.name())
                    .append(", УНП ").append(cp.unp())
                    .append(", счёт ").append(cp.account())
                    .append(" (").append(cp.bank()).append(")\n"));
            if (list.size() > 10) {
                reply.append("… и ещё ").append(list.size() - 10).append(".");
            }
            return reply.toString().strip();
        }
    }

    private String onDocuments(UUID sessionId, IntentRequest request) {
        // Назван номер конкретного документа → это статус одного документа,
        // а не список (модель иногда путает LIST_DOCUMENTS/DOCUMENT_STATUS —
        // решает код, не модель).
        if (firstSlot(request, "docNumber") != null) {
            return onDocumentStatus(sessionId, request);
        }
        long step = trace.startStep(sessionId, Intent.LIST_DOCUMENTS.name(),
                BankApiPort.OP_DOCUMENTS);
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (bankApi == null) {
                return apiNotWired(sessionId, Intent.LIST_DOCUMENTS, step);
            }
            long clientId = resolveClientId(request, sessionId, Intent.LIST_DOCUMENTS);
            DocumentFilter filter = new DocumentFilter(
                    firstSlot(request, "docType"),
                    parseInteger(firstSlot(request, "statusId")),
                    parseDate(firstSlot(request, "dateFrom")),
                    parseDate(firstSlot(request, "dateTo")),
                    parseBoolean(firstSlot(request, "isFavorite")),
                    50, 0);
            ApiCall<List<DocumentDto>> call = callApiWithRetry(sessionId, Intent.LIST_DOCUMENTS,
                    BankApiPort.OP_DOCUMENTS, () -> bankApi.getDocuments(clientId, filter), step);
            if (!call.result().isOk()) {
                return apiFailure(sessionId, Intent.LIST_DOCUMENTS, call, "документов");
            }
            List<DocumentDto> list = call.result().value();
            // Фильтр по контрагенту — на стороне агента (API документов фильтрует
            // только по типу/статусу/периоду/избранному). Имя и УНП — дословно
            // из справочника документа, не выдумываем.
            String cpName = firstSlot(request, "counterpartyName", "recipientName");
            String cpUnp = firstSlot(request, "counterpartyUnp", "recipientUnp");
            if (cpName != null || cpUnp != null) {
                String nameNeedle = cpName == null ? null : cpName.trim().toLowerCase();
                String unpNeedle = cpUnp == null ? null : cpUnp.trim();
                list = list.stream().filter(d -> {
                    boolean nameOk = nameNeedle == null
                            || d.attribute("COMMON_COLUMNS_CONTRAGENT").toLowerCase().contains(nameNeedle);
                    boolean unpOk = unpNeedle == null
                            || unpNeedle.equals(d.attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER"));
                    return nameOk && unpOk;
                }).toList();
            }
            // «Сколько документов на сумму больше N» / «меньше N» — агрегация кодом
            // (сумма лежит в attributes, API фильтра по сумме нет; модель цифры
            // не считает — ADR-7).
            String amountCompare = firstSlot(request, "amountCompare");
            Long amountLimit = parseLongOrNull(firstSlot(request, "amountLimit"));
            if (amountLimit != null && amountCompare != null) {
                list = list.stream().filter(d -> compareAmount(d.attribute("COMMON_COLUMNS_AMOUNT"),
                        amountCompare, amountLimit)).toList();
            }
            trace.recordEvidence("documents.count", String.valueOf(list.size()),
                    FactSource.API_FACT, apiOrigin(BankApiPort.OP_DOCUMENTS));
            trace.finishStep(call.stepId(), list.isEmpty() ? StepStatus.EMPTY : StepStatus.DONE);
            sessions.update(sessionId, SessionState.SEARCH_PRESENTED,
                    Intent.LIST_DOCUMENTS.name(), null, null);
            if (list.isEmpty()) {
                if (cpName != null || cpUnp != null) {
                    return "Документов с контрагентом «" + (cpName != null ? cpName : cpUnp)
                            + "» по заданным фильтрам нет — честный пустой ответ. "
                            + "Контрагента проверяю по справочнику документа, ничего не выдумываю.";
                }
                if (amountLimit != null) {
                    return "Документов с суммой " + amountCompare + " "
                            + formatMoney(amountLimit, "BYN") + " нет — честный пустой ответ.";
                }
                return "По заданным фильтрам документов нет — честный пустой ответ.";
            }
            if (amountLimit != null) {
                return "Документов с суммой " + amountCompare + " "
                        + formatMoney(amountLimit, "BYN") + ": " + list.size() + " — честный подсчёт кодом.";
            }
            // Подсказка следующего шага (демо-сценарий «оплати последний документ X»):
            // самый свежий документ — черновик (17000) → предлагаем подписать одной
            // фразой; id сохраняем в pending_step pay.draft, чтобы «да» подписало
            // именно его. Инвариант 1 не тронут: подпись по-прежнему только после
            // явного «да» и второго подтверждения GRANTED.
            StringBuilder reply = new StringBuilder("Нашёл документов: ").append(list.size()).append("\n");
            list.stream().limit(10).forEach(d -> reply.append(formatDocumentLine(d)));
            if (list.size() > 10) {
                reply.append("… и ещё ").append(list.size() - 10).append(".");
            }
            if (list.get(0).status().id() == 17000) {
                sessions.update(sessionId, SessionState.AWAITING_CONFIRMATION,
                        Intent.CREATE_DOCUMENT.name(), "Подтвердите оплату черновика.",
                        "pay.draft:" + list.get(0).id() + ":" + clientId);
                reply.append("\nСамый свежий — черновик. Подписать и исполнить его? ")
                        .append("Ответьте «да» или «нет».");
            }
            return reply.toString().strip();
        }
    }

    /** Фильтр по сумме документа: compare ∈ больше/меньше/равно; null — неизвестная сумма (не включаем). */
    private static boolean compareAmount(String raw, String compare, long limit) {
        Long value = parseDecimalMinor(raw);
        if (value == null) {
            return false;
        }
        return switch (compare) {
            case "больше" -> value > limit;
            case "меньше" -> value < limit;
            case "равно" -> value == limit;
            default -> false;
        };
    }

    /** «12 822,56» / «38297.22» → минорные единицы; null — не число. */
    private static Long parseDecimalMinor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.trim().replace(" ", "").replace(",", ".");
        if (!cleaned.matches("\\d+(\\.\\d{1,2})?")) {
            return null;
        }
        String[] parts = cleaned.split("\\.");
        long whole = Long.parseLong(parts[0]);
        long frac = parts.length > 1
                ? Long.parseLong(parts[1].length() == 1 ? parts[1] + "0" : parts[1]) : 0;
        return whole * 100 + frac;
    }

    private String onDocumentStatus(UUID sessionId, IntentRequest request) {
        long step = trace.startStep(sessionId, Intent.DOCUMENT_STATUS.name(),
                BankApiPort.OP_DOCUMENTS);
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (bankApi == null) {
                return apiNotWired(sessionId, Intent.DOCUMENT_STATUS, step);
            }
            String number = firstSlot(request, "docNumber", "query");
            if (number == null) {
                trace.finishStep(step, StepStatus.SKIPPED_NEEDS_INPUT);
                sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION,
                        Intent.DOCUMENT_STATUS.name(),
                        "Назовите номер документа.", "document.status");
                return "Назовите, пожалуйста, номер документа — найду его статус.";
            }
            long clientId = resolveClientId(request, sessionId, Intent.DOCUMENT_STATUS);
            String needle = number.trim();
            ApiCall<List<DocumentDto>> call = callApiWithRetry(sessionId, Intent.DOCUMENT_STATUS,
                    BankApiPort.OP_DOCUMENTS,
                    () -> bankApi.getDocuments(clientId, DocumentFilter.all()), step);
            if (!call.result().isOk()) {
                return apiFailure(sessionId, Intent.DOCUMENT_STATUS, call, "документов");
            }
            Optional<DocumentDto> found = call.result().value().stream()
                    .filter(d -> needle.equals(d.attribute("COMMON_COLUMNS_DOC_NUMBER"))
                            || needle.equals(String.valueOf(d.id())))
                    .findFirst();
            trace.finishStep(call.stepId(), found.isPresent() ? StepStatus.DONE : StepStatus.EMPTY);
            sessions.update(sessionId, SessionState.AWAITING_INTENT,
                    Intent.DOCUMENT_STATUS.name(), null, null);
            if (found.isEmpty()) {
                return "Документ с номером «" + needle + "» не найден. Данные не выдумываю — "
                        + "проверьте номер или покажите список документов.";
            }
            DocumentDto document = found.get();
            trace.recordEvidence("document.status", document.status().name(),
                    FactSource.API_FACT, apiOrigin(BankApiPort.OP_DOCUMENTS));
            return "Документ № " + document.attribute("COMMON_COLUMNS_DOC_NUMBER")
                    + " от " + document.attribute("COMMON_COLUMNS_DOC_DATE")
                    + ": статус «" + document.status().name() + "», сумма "
                    + formatMoneyMinorString(document.attribute("COMMON_COLUMNS_AMOUNT"), "BYN")
                    + ", контрагент " + document.attribute("COMMON_COLUMNS_CONTRAGENT") + ".";
        }
    }

    private String onCreateDocument(UUID sessionId, IntentRequest request, long userMessageId) {
        // Продолжение сценария «подписать единственный найденный черновик»:
        // сессия показала черновик (pending_step pay.draft) — «да» создаёт документ
        // с его реквизитами и сразу переходит к подтверждению подписи.
        String pendingStep = sessions.find(sessionId)
                .map(SessionRepository.SessionSnapshot::pendingStep).orElse(null);
        if (pendingStep != null && pendingStep.startsWith("pay.draft")
                && firstSlot(request, "answer") != null) {
            String answer = firstSlot(request, "answer").toLowerCase(java.util.Locale.ROOT);
            if (answer.startsWith("нет")) {
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.CREATE_DOCUMENT.name(), null, null);
                return "Хорошо, документ не создаю. Что-нибудь ещё?";
            }
            String[] payParts = pendingStep.split(":");
            String storedId = payParts.length > 1 ? payParts[1] : "";
            String storedClientId = payParts.length > 2 ? payParts[2] : null;
            long draftId = parseLongOrNull(storedId) == null ? 0L : parseLongOrNull(storedId);
            if (draftId <= 0) {
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.CREATE_DOCUMENT.name(), null, null);
                return "Черновик не найден — назовите сумму и контрагента, создам заново.";
            }
            // Реквизиты черновика — из банка (справочник клиента, ADR-14).
            long step = trace.startStep(sessionId, Intent.CREATE_DOCUMENT.name(),
                    BankApiPort.OP_DOCUMENTS);
            long refClientId = storedClientId != null && parseLongOrNull(storedClientId) != null
                    ? parseLongOrNull(storedClientId)
                    : resolveClientId(request, sessionId, Intent.CREATE_DOCUMENT);
            ApiCall<List<DocumentDto>> refCall = callApiWithRetry(sessionId,
                    Intent.CREATE_DOCUMENT, BankApiPort.OP_DOCUMENTS,
                    () -> bankApi.getDocuments(refClientId, DocumentFilter.all()), step);
            if (!refCall.result().isOk()) {
                return apiFailure(sessionId, Intent.CREATE_DOCUMENT, refCall, "документов");
            }
            DocumentDto source = refCall.result().value().stream()
                    .filter(d -> String.valueOf(d.id()).equals(storedId))
                    .findFirst().orElse(null);
            if (source == null) {
                sessions.update(sessionId, SessionState.AWAITING_INTENT,
                        Intent.CREATE_DOCUMENT.name(), null, null);
                return "Черновик в банке не найден — назовите сумму и контрагента.";
            }
            String cpName = source.attribute("COMMON_COLUMNS_CONTRAGENT");
            String cpUnp = source.attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER");
            Long amount = parseDecimalMinor(source.attribute("COMMON_COLUMNS_AMOUNT"));
            trace.finishStep(step, StepStatus.DONE);
            sessions.update(sessionId, SessionState.AWAITING_INTENT,
                    Intent.CREATE_DOCUMENT.name(), null, null);
            Map<String, String> slots = new java.util.LinkedHashMap<>();
            slots.put("clientId", String.valueOf(refClientId));
            slots.put("counterpartyName", cpName);
            slots.put("counterpartyUnp", cpUnp);
            if (amount != null) {
                slots.put("amountMinor", String.valueOf(amount));
            }
            if (source.attribute("COMMON_COLUMNS_DOC_DATE") != null
                    && !source.attribute("COMMON_COLUMNS_DOC_DATE").isBlank()) {
                slots.put("dateFrom", toIsoDate(source.attribute("COMMON_COLUMNS_DOC_DATE")));
            }
            slots.put("docDateSource", "copy");
            return onCreateDocument(sessionId, new IntentRequest(Intent.CREATE_DOCUMENT,
                    slots, 0.9, "оплати черновик " + storedId), userMessageId);
        }
        long mainStep = trace.startStep(sessionId, Intent.CREATE_DOCUMENT.name(),
                BankApiPort.OP_DOCUMENT_CREATE);
        try (TraceService.StepScope scope = trace.openStep(mainStep)) {
            if (bankApi == null) {
                return apiNotWired(sessionId, Intent.CREATE_DOCUMENT, mainStep);
            }
            long clientId = resolveClientId(request, sessionId, Intent.CREATE_DOCUMENT);
            String cpName = firstSlot(request, "counterpartyName", "recipientName");
            String cpUnp = firstSlot(request, "counterpartyUnp", "recipientUnp");
            String amountRaw = firstSlot(request, "amountMinor", "amount");
            Long amount = parseLongOrNull(amountRaw);
            String refNumber = firstSlot(request, "docNumber");

            // «Создай документ такой же, как № …»: реквизиты контрагента берём из
            // существующего документа клиента (это его справочник — ADR-14),
            // ничего не выдумываем. Модель уже извлекла docNumber и сумму.
            if (cpName == null && cpUnp == null && refNumber != null) {
                ApiCall<List<DocumentDto>> refCall = callApiWithRetry(sessionId,
                        Intent.CREATE_DOCUMENT, BankApiPort.OP_DOCUMENTS,
                        () -> bankApi.getDocuments(clientId, DocumentFilter.all()), mainStep);
                if (!refCall.result().isOk()) {
                    return apiFailure(sessionId, Intent.CREATE_DOCUMENT, refCall, "документов");
                }
                String needle = refNumber.trim();
                Optional<DocumentDto> ref = refCall.result().value().stream()
                        .filter(d -> needle.equals(d.attribute("COMMON_COLUMNS_DOC_NUMBER"))
                                || needle.equals(String.valueOf(d.id())))
                        .findFirst();
                if (ref.isEmpty()) {
                    trace.finishStep(mainStep, StepStatus.SKIPPED_NEEDS_INPUT);
                    sessions.update(sessionId, SessionState.AWAITING_PAYMENT_DETAILS,
                            Intent.CREATE_DOCUMENT.name(),
                            "Документ-образец не найден.", "document.details");
                    return "Документ № " + needle + " не нашёл в ваших документах — данные "
                            + "не выдумываю. Назовите контрагента (название или УНП) и сумму.";
                }
                cpName = ref.get().attribute("COMMON_COLUMNS_CONTRAGENT");
                cpUnp = ref.get().attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER");
                trace.recordEvidence("document.refCounterparty",
                        cpName + " (УНП " + cpUnp + ") из документа № " + needle,
                        FactSource.API_FACT, apiOrigin(BankApiPort.OP_DOCUMENTS));
            }

            boolean haveCounterparty = cpName != null || cpUnp != null;
            boolean haveAmount = amount != null && amount > 0;
            if (!haveCounterparty || !haveAmount) {
                // Спрашиваем только то, чего не хватает; названное — не переспрашиваем.
                trace.finishStep(mainStep, StepStatus.SKIPPED_NEEDS_INPUT);
                String recognized = "";
                if (haveAmount) {
                    recognized = " Сумму " + formatMoney(amount, "BYN") + " уже записал.";
                }
                if (haveCounterparty) {
                    recognized = " Контрагента «" + (cpName != null ? cpName : cpUnp)
                            + "» уже записал.";
                }
                sessions.update(sessionId, SessionState.AWAITING_PAYMENT_DETAILS,
                        Intent.CREATE_DOCUMENT.name(),
                        haveCounterparty ? "Нужна сумма." : "Нужен контрагент.",
                        haveCounterparty
                                ? "document.details:" + (cpName != null ? cpName : cpUnp)
                                : "document.details");
                if (!haveCounterparty) {
                    return "Контрагента не понял — назовите название или УНП из справочника "
                            + "(реквизиты беру только из справочника клиента)." + recognized;
                }
                return "Назовите, пожалуйста, сумму документа." + recognized;
            }

            final String resolvedCpName = cpName;
            final String resolvedCpUnp = cpUnp;
            ApiCall<List<CounterpartyDto>> cpCall = callApiWithRetry(sessionId,
                    Intent.CREATE_DOCUMENT, BankApiPort.OP_COUNTERPARTIES,
                    () -> bankApi.getCounterparties(clientId, resolvedCpUnp, resolvedCpName), mainStep);
            if (!cpCall.result().isOk()) {
                return apiFailure(sessionId, Intent.CREATE_DOCUMENT, cpCall, "контрагентов");
            }
            List<CounterpartyDto> matches = cpCall.result().value();
            if (matches.isEmpty()) {
                trace.finishStep(cpCall.stepId(), StepStatus.SKIPPED_NEEDS_INPUT);
                sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION,
                        Intent.CREATE_DOCUMENT.name(),
                        "Контрагент не найден в справочнике.", "document.counterparty");
                return "В справочнике клиента нет контрагента «"
                        + (cpName != null ? cpName : cpUnp) + "». Реквизиты не выдумываю: "
                        + "уточните название/УНП или сначала добавьте контрагента.";
            }
            if (matches.size() > 1) {
                trace.finishStep(cpCall.stepId(), StepStatus.SKIPPED_NEEDS_INPUT);
                StringBuilder variants = new StringBuilder();
                matches.stream().limit(5).forEach(cp -> variants.append("• ")
                        .append(cp.name()).append(", УНП ").append(cp.unp())
                        .append(", счёт ").append(cp.account()).append("\n"));
                sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION,
                        Intent.CREATE_DOCUMENT.name(),
                        "Несколько контрагентов — уточните УНП.", "document.counterparty");
                return "Нашёл несколько контрагентов. Уточните, пожалуйста, УНП:\n"
                        + variants.toString().strip();
            }
            CounterpartyDto counterparty = matches.get(0);

            ApiCall<ClientDto> clientCall = callApiWithRetry(sessionId, Intent.CREATE_DOCUMENT,
                    BankApiPort.OP_CLIENT_GET, () -> bankApi.getClient(clientId), mainStep);
            if (!clientCall.result().isOk()) {
                return apiFailure(sessionId, Intent.CREATE_DOCUMENT, clientCall, "клиента");
            }
            ClientDto client = clientCall.result().value();
            if (client.accounts() == null || client.accounts().isEmpty()) {
                trace.finishStep(mainStep, StepStatus.SKIPPED_NEEDS_INPUT);
                sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION,
                        Intent.CREATE_DOCUMENT.name(), "У клиента нет счетов.", "document.account");
                return "У клиента нет открытых счетов — платёжный документ создать нельзя.";
            }
            String requestedAccount = firstSlot(request, "accountNumber", "accountId");
            String account;
            if (requestedAccount != null) {
                if (!client.accounts().contains(requestedAccount)) {
                    trace.finishStep(mainStep, StepStatus.SKIPPED_NEEDS_INPUT);
                    sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION,
                            Intent.CREATE_DOCUMENT.name(), "Счёт не принадлежит клиенту.",
                            "document.account");
                    return "Счёт " + requestedAccount + " не принадлежит клиенту. Доступные счета: "
                            + String.join(", ", client.accounts()) + ". Уточните, пожалуйста.";
                }
                account = requestedAccount;
            } else {
                account = client.accounts().get(0);
                recordAssumption(sessionId, Intent.CREATE_DOCUMENT, "accountNumber", account);
            }

            String currency = firstSlot(request, "currency");
            if (currency == null) {
                currency = "BYN";
                recordAssumption(sessionId, Intent.CREATE_DOCUMENT, "currency", currency);
            }
            String purpose = firstSlot(request, "purpose");
            if (purpose == null) {
                purpose = "Оплата по документу";
                recordAssumption(sessionId, Intent.CREATE_DOCUMENT, "purpose", purpose);
            }
            LocalDate docDate = parseDate(firstSlot(request, "dateFrom"));
            if (docDate == null) {
                docDate = LocalDate.now(ZoneOffset.UTC);
                recordAssumption(sessionId, Intent.CREATE_DOCUMENT, "docDate",
                        docDate.toString());
            } else {
                trace.recordEvidence("docDate", docDate.toString(), FactSource.USER_INPUT,
                        messageOrigin(userMessageId));
            }
            String newDocNumber = "AI-" + UUID.randomUUID().toString()
                    .substring(0, 8).toUpperCase(Locale.ROOT);

            trace.recordEvidence("amountMinor", String.valueOf(amount), FactSource.USER_INPUT,
                    messageOrigin(userMessageId));
            trace.recordEvidence("counterpartyUnp", counterparty.unp(), FactSource.API_FACT,
                    apiOrigin(BankApiPort.OP_COUNTERPARTIES));
            trace.recordEvidence("customerAccount", account, FactSource.API_FACT,
                    apiOrigin(BankApiPort.OP_CLIENT_GET));

            String createKey = UUID.randomUUID().toString();
            ApiCall<DocumentIdResponse> createCall = callApiWithRetry(sessionId,
                    Intent.CREATE_DOCUMENT, BankApiPort.OP_DOCUMENT_CREATE,
                    () -> bankApi.createDocument(clientId,
                            new CreateDocumentRequest("PAYDOCBY",
                                    bankApiProps == null ? "MOBILE_CLIENT" : bankApiProps.getServiceType(),
                                    bankApiProps == null ? 30700047L : bankApiProps.getCustomerCreatorId()),
                            createKey),
                    mainStep);
            if (!createCall.result().isOk()) {
                return apiFailure(sessionId, Intent.CREATE_DOCUMENT, createCall, "черновик документа");
            }
            long bankDocumentId = createCall.result().value().id();

            List<DocumentDto.Attribute> attributes = documentAttributes(client, counterparty, account,
                    amount, currency, purpose, newDocNumber, docDate);
            ApiCall<DocumentDto> patchCall = callApiWithRetry(sessionId, Intent.CREATE_DOCUMENT,
                    BankApiPort.OP_DOCUMENT_PATCH,
                    () -> bankApi.patchDocument(clientId, bankDocumentId,
                            new PatchDocumentRequest(null, attributes)),
                    createCall.stepId());
            if (!patchCall.result().isOk()) {
                return apiFailure(sessionId, Intent.CREATE_DOCUMENT, patchCall,
                        "заполнение реквизитов документа");
            }

            UUID draftId = documents.insertDraft(sessionId, clientId, bankDocumentId, account,
                    amount, currency, counterparty.counterpartyId(), counterparty.unp(),
                    counterparty.name(), counterparty.account(), counterparty.bank(),
                    counterparty.bic(), purpose, newDocNumber, docDate, UUID.randomUUID(),
                    Instant.now().plus(Duration.ofHours(24)));
            UUID confirmationId = documents.insertConfirmation(draftId);
            trace.finishStep(patchCall.stepId(), StepStatus.DONE);
            trace.recordEvidence("document.bankId", String.valueOf(bankDocumentId),
                    FactSource.API_FACT, apiOrigin(BankApiPort.OP_DOCUMENT_CREATE));

            String ask = "Черновик документа № " + newDocNumber + " создан: "
                    + formatMoney(amount, currency) + " контрагенту " + counterparty.name()
                    + " (УНП " + counterparty.unp() + "), счёт списания " + account
                    + ". Подписать и отправить в банк? Ответьте «да» или «нет».";
            sessions.update(sessionId, SessionState.AWAITING_CONFIRMATION,
                    Intent.CREATE_DOCUMENT.name(), ask,
                    "document.sign:" + draftId + ":" + confirmationId);
            return ask;
        }
    }

    private String onConfirmDocument(UUID sessionId, String pendingStep, boolean yes, boolean no,
                                     long userMessageId) {
        String[] parts = pendingStep.split(":");
        if (parts.length < 3) {
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.CONFIRM_PAYMENT.name(),
                    null, null);
            return "Состояние подтверждения повреждено — создайте документ заново.";
        }
        UUID draftId;
        UUID confirmationId;
        try {
            draftId = UUID.fromString(parts[1]);
            confirmationId = UUID.fromString(parts[2]);
        } catch (IllegalArgumentException e) {
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.CONFIRM_PAYMENT.name(),
                    null, null);
            return "Состояние подтверждения повреждено — создайте документ заново.";
        }

        Optional<DocumentRepository.DraftRow> draftOpt = documents.findDraft(draftId);
        Optional<DocumentRepository.ConfirmationRow> confOpt = documents.findConfirmation(confirmationId);
        if (draftOpt.isEmpty() || confOpt.isEmpty()) {
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.CONFIRM_PAYMENT.name(),
                    null, null);
            return "Активного документа для подтверждения нет — подтверждать нечего.";
        }
        DocumentRepository.DraftRow draft = draftOpt.get();
        DocumentRepository.ConfirmationRow confirmation = confOpt.get();

        if (no) {
            if (confirmation.state() == ConfirmationState.REQUESTED) {
                documents.deny(confirmationId, userMessageId);
            }
            documents.updateStatus(draftId, DraftStatus.CANCELLED);
            sessions.update(sessionId, SessionState.CANCELLED, Intent.CONFIRM_PAYMENT.name(), null, null);
            trace.recordEvidence("document.cancelled", String.valueOf(draft.bankDocumentId()),
                    FactSource.USER_INPUT, messageOrigin(userMessageId));
            return "Отменил документ № " + draft.docNumber() + " — в банк ничего не отправлено, "
                    + "он остался черновиком. Когда понадобится, создам заново.";
        }

        // Инвариант 1: подпись только при явном «да» и GRANTED.
        if (draft.status() == DraftStatus.EXECUTED) {
            Optional<Long> existing = documents.findBankDocumentId(draftId);
            sessions.update(sessionId, SessionState.EXECUTED, Intent.CONFIRM_PAYMENT.name(), null, null);
            return "Этот документ уже исполнен: id " + existing.orElse(draft.bankDocumentId())
                    + ". Второй раз не подписываю.";
        }
        boolean granted;
        if (confirmation.state() == ConfirmationState.REQUESTED) {
            granted = documents.grant(confirmationId, userMessageId);
        } else if (confirmation.state() == ConfirmationState.GRANTED) {
            granted = true;
        } else {
            sessions.update(sessionId, SessionState.CANCELLED, Intent.CONFIRM_PAYMENT.name(),
                    "Подтверждение уже закрыто (" + confirmation.state() + ").", null);
            return "Окно подтверждения уже закрыто (состояние: " + confirmation.state()
                    + "). Документ не подписывался. Создайте заново.";
        }
        if (!granted) {
            sessions.update(sessionId, SessionState.CANCELLED, Intent.CONFIRM_PAYMENT.name(), null, null);
            return "Подтверждение уже закрыто другим событием — документ не подписывался.";
        }

        long step = trace.startStep(sessionId, Intent.CONFIRM_PAYMENT.name(), "document.sign");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (bankApi == null) {
                return apiNotWired(sessionId, Intent.CONFIRM_PAYMENT, step);
            }
            String signature = Base64.getEncoder().encodeToString(
                    ("demo-sign:" + confirmationId).getBytes());
            SignDocumentRequest signRequest = new SignDocumentRequest(
                    bankApiProps == null ? 30700047L : bankApiProps.getSignerId(),
                    draft.clientId(),
                    bankApiProps == null ? "GOS_ECP" : bankApiProps.getSignType(),
                    signature, null);
            ApiCall<DocumentDto> call = callApiWithRetry(sessionId, Intent.CONFIRM_PAYMENT,
                    BankApiPort.OP_DOCUMENT_SIGN,
                    () -> bankApi.signDocument(draft.clientId(), draft.bankDocumentId(),
                            signRequest, confirmationId.toString()), step);
            if (!call.result().isOk()) {
                documents.updateStatus(draftId, DraftStatus.CONFIRMED);
                trace.finishStep(call.stepId(), StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.AWAITING_CONFIRMATION,
                        Intent.CONFIRM_PAYMENT.name(),
                        "Банк недоступен, документ не подписан. Ваше «да» сохранено — могу повторить.",
                        pendingStep);
                return "«Банк» отвечает ошибкой даже после повторной попытки — документ НЕ подписан. "
                        + "Ваше «да» сохранено: могу подписать, когда банк оживёт.";
            }
            DocumentDto executed = call.result().value();
            documents.recordBankDocumentId(confirmationId, executed.id());
            documents.updateStatus(draftId, DraftStatus.EXECUTED);
            trace.finishStep(call.stepId(), StepStatus.DONE);
            trace.recordEvidence("document.bankId", String.valueOf(executed.id()),
                    FactSource.API_FACT, apiOrigin(BankApiPort.OP_DOCUMENT_SIGN));
            trace.recordEvidence("document.status", executed.status().name(),
                    FactSource.API_FACT, apiOrigin(BankApiPort.OP_DOCUMENT_SIGN));
            sessions.update(sessionId, SessionState.EXECUTED, Intent.CONFIRM_PAYMENT.name(), null, null);
            return "✅ Документ № " + draft.docNumber() + " подписан и исполнен банком "
                    + "(id " + executed.id() + ", статус «" + executed.status().name() + "»).";
        }
    }

    private List<DocumentDto.Attribute> documentAttributes(ClientDto client, CounterpartyDto cp,
                                                           String account, long amountMinor,
                                                           String currency, String purpose,
                                                           String docNumber, LocalDate docDate) {
        List<DocumentDto.Attribute> attributes = new ArrayList<>();
        attributes.add(new DocumentDto.Attribute("PAYMENT_TYPE", "1"));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CUSTOMER_UNP", client.unp()));
        attributes.add(new DocumentDto.Attribute("CONTRAGENT_BANK_NAME", cp.bank()));
        attributes.add(new DocumentDto.Attribute("PAYMENT_PURPOSE", purpose));
        attributes.add(new DocumentDto.Attribute("PAYMENT_URGENCY", "21"));
        attributes.add(new DocumentDto.Attribute("CHARGES_TYPE", "1"));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_DOC_DATE", docDate.format(DOC_DATE)));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_DOC_NUMBER", docNumber));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CUSTOMER_ACCOUNT", account));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CUSTOMER_CURRENCY_CODE",
                "BYN".equals(currency) ? "933" : "000"));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT", cp.name()));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER",
                cp.unp()));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT_ACCOUNT", cp.account()));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT_BANK_BIC", cp.bic()));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT_BANK_COUNTRY_CODE", "112"));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_AMOUNT", formatMinorPlain(amountMinor)));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_DATE_RECEIVED", null));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_DATE_EXECUTION", null));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_DOC_REFERENCE",
                "IFT" + String.format("%011d", System.currentTimeMillis() % 100_000_000_000L)));
        return attributes;
    }

    private String formatDocumentLine(DocumentDto document) {
        return "• № " + document.attribute("COMMON_COLUMNS_DOC_NUMBER")
                + " от " + document.attribute("COMMON_COLUMNS_DOC_DATE")
                + " — " + document.attribute("COMMON_COLUMNS_CONTRAGENT")
                + ", " + formatMoneyMinorString(document.attribute("COMMON_COLUMNS_AMOUNT"), "BYN")
                + ", статус «" + document.status().name() + "»"
                + (document.isFavorite() ? ", избранный" : "") + "\n";
    }

    private long resolveClientId(IntentRequest request, UUID sessionId, Intent intent) {
        String raw = firstSlot(request, "clientId");
        if (raw != null) {
            Long parsed = parseLongOrNull(raw);
            if (parsed != null && parsed > 0) {
                return parsed;
            }
        }
        long fallback = bankApiProps == null ? 2000000020L : bankApiProps.getDefaultClientId();
        recordAssumption(sessionId, intent, "clientId", String.valueOf(fallback));
        return fallback;
    }

    private void recordAssumption(UUID sessionId, Intent intent, String field, String value) {
        long step = trace.startStep(sessionId, intent.name(), "assumption");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            trace.recordEvidence(field, value, FactSource.ASSUMPTION, "rule:default");
            trace.finishStep(step, StepStatus.DONE);
        }
    }

    private String apiNotWired(UUID sessionId, Intent intent, long step) {
        trace.finishStep(step, StepStatus.FAILED_FATAL);
        sessions.update(sessionId, SessionState.AWAITING_INTENT, intent.name(), null, null);
        return "Новый API банка не подключён в этой конфигурации — данные не выдумываю.";
    }

    private <T> String apiFailure(UUID sessionId, Intent intent, ApiCall<T> call, String what) {
        trace.finishStep(call.stepId(), StepStatus.FAILED_FATAL);
        sessions.update(sessionId, SessionState.AWAITING_INTENT, intent.name(),
                "Банк не отдал данные: " + call.result().error().message(), null);
        String message = call.result().error() == null ? "неизвестная ошибка"
                : call.result().error().message();
        return "Не удалось получить " + what + " из банка: " + message
                + ". Данные не выдумываю — попробуйте позже или уточните запрос.";
    }

    private <T> ApiCall<T> callApiWithRetry(UUID sessionId, Intent intent, String operation,
                                            Supplier<BankApiResult<T>> call, long step) {
        BankApiResult<T> first = runApiAttempt(step, call);
        if (first.isOk() || !first.retryable()) {
            return new ApiCall<>(first, step);
        }
        trace.finishStep(step, StepStatus.FAILED_RETRYABLE);
        long retryStep = trace.startStep(sessionId, intent.name(), operation + ".retry");
        sleepBackoff();
        return new ApiCall<>(runApiAttempt(retryStep, call), retryStep);
    }

    private <T> BankApiResult<T> runApiAttempt(long stepId, Supplier<BankApiResult<T>> call) {
        try (TraceService.StepScope scope = trace.openStep(stepId)) {
            return call.get();
        }
    }

    private String firstSlot(IntentRequest request, String... names) {
        for (String name : names) {
            String value = request.slots().get(name);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private Integer parseInteger(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Integer.valueOf(raw.replaceAll("[^0-9-]", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Boolean parseBoolean(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("да") || value.equals("true") || value.equals("1")) {
            return true;
        }
        if (value.startsWith("нет") || value.equals("false") || value.equals("0")) {
            return false;
        }
        return null;
    }

    /** «08.11.2026» → ISO-дата (2026-11-08); иначе как есть. */
    private static String toIsoDate(String raw) {
        if (raw != null && raw.length() == 10 && raw.indexOf('.') > 0) {
            try {
                return LocalDate.parse(raw,
                        java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")).toString();
            } catch (DateTimeParseException e) {
                return raw;
            }
        }
        return raw;
    }

    private LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        try {
            return LocalDate.parse(value.length() > 10 ? value.substring(0, 10) : value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private String formatMinorPlain(long minor) {
        return String.format("%d.%02d", minor / 100, minor % 100);
    }

    private String formatMoneyMinorString(String amount, String currency) {
        if (amount == null || amount.isBlank()) {
            return "сумма не указана";
        }
        return amount + " " + currency;
    }

    // ==================== прогноз ====================

    private String onForecast(UUID sessionId, IntentRequest request) {
        // Гибрид (ADR-7): цифры считает код (ForecastCalculator по фактическим
        // транзакциям «банка»), модель только оформляет текст. Никаких чисел из модели.
        String accountId = slotOrDefault(request, "accountId",
                SyntheticDataGenerator.ACCOUNT_ID, sessionId, Intent.FORECAST);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        int weeks = 8;

        long step = trace.startStep(sessionId, Intent.FORECAST.name(), "forecast.compute");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            ForecastCalculator.Computation c = forecast.compute(accountId, today, weeks);
            if (c.envelope().status() == Envelope.Status.UPSTREAM_ERROR) {
                trace.finishStep(step, StepStatus.FAILED_FATAL);
                sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.FORECAST.name(), null, null);
                return "«Банк» не отдал историю транзакций — цифры прогноза посчитать не на чем, "
                        + "выдумывать их не буду. Попробуйте чуть позже.";
            }
            // Факты: агрегаты по неделям (источник — вызов transactions.search).
            for (ForecastCalculator.Aggregates w : c.weekAggregates()) {
                trace.recordEvidence("forecast.week:" + w.from() + ".." + w.to(),
                        "in=" + w.inflowMinor() + ",out=" + w.outflowMinor()
                                + ",net=" + w.netMinor() + ",hasData=" + w.hasData(),
                        FactSource.API_FACT, apiOrigin(BankPort.OP_SEARCH));
            }
            // Допущение: методика тренда и проекции — правило кода, не факт «банка».
            trace.recordEvidence("forecast.trend", c.trend(), FactSource.ASSUMPTION, "rule:trend");
            if (c.envelope().payload() != null) {
                for (var gap : c.envelope().payload().dataGaps()) {
                    trace.recordEvidence("forecast.dataGap:" + gap.field(), gap.reason(),
                            FactSource.API_FACT, "rule:data-coverage");
                }
            }
            trace.finishStep(step, c.envelope().status() == Envelope.Status.EMPTY
                    ? StepStatus.EMPTY : StepStatus.DONE);

            if (c.envelope().status() == Envelope.Status.EMPTY) {
                sessions.update(sessionId, SessionState.SEARCH_PRESENTED, Intent.FORECAST.name(),
                        "Недостаточно данных для прогноза.", null);
                return "Недостаточно данных для прогноза — это честный пустой ответ. "
                        + "Пополните историю транзакций.";
            }

            sessions.update(sessionId, SessionState.SEARCH_PRESENTED, Intent.FORECAST.name(), null, null);
            String text = forecast.deterministicText(c);
            // Модель только комментирует (качественно), числа не трогает; при недоступности — без неё.
            String comment = phraseForecast(sessionId, c);
            if (comment != null && !comment.isBlank()) {
                text = text + "Комментарий модели: " + comment.strip() + "\n";
            }
            return text;
        }
    }

    /** Оформление прогноза моделью (LLM_INFERENCE в трейсе). Цифры модели не доверяем. */
    private String phraseForecast(UUID sessionId, ForecastCalculator.Computation c) {
        long step = trace.startStep(sessionId, Intent.FORECAST.name(), "forecast.phrase");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            if (llm == null || prompts == null || !llm.isConfigured()) {
                trace.finishStep(step, StepStatus.SKIPPED_NEEDS_INPUT);
                return null;
            }
            try {
                StringBuilder aggregates = new StringBuilder("{");
                for (ForecastCalculator.Aggregates w : c.weekAggregates()) {
                    aggregates.append("\"").append(w.from()).append("..").append(w.to())
                            .append("\":{\"in\":").append(w.inflowMinor())
                            .append(",\"out\":").append(w.outflowMinor())
                            .append(",\"hasData\":").append(w.hasData()).append("},");
                }
                aggregates.append("\"trend\":\"").append(c.trend()).append("\"}");
                String user = "Агрегаты (код): " + aggregates + "\n"
                        + "Пробелы данных: " + c.envelope().payload().dataGaps().size() + "\n"
                        + "Напиши короткий комментарий.";
                String comment = llm.completeText(prompts.forecastSystem(), user);
                trace.recordEvidence("forecast.comment", comment, FactSource.LLM_INFERENCE, "llm:forecast");
                trace.finishStep(step, StepStatus.DONE);
                return comment;
            } catch (com.enerjy.bankService.agent.llm.LlmUnavailableException e) {
                trace.finishStep(step, StepStatus.SKIPPED_NEEDS_INPUT);
                return null;
            }
        }
    }

    // ==================== служебные интенты ====================

    private String onAmbiguous(UUID sessionId) {
        return onAmbiguous(sessionId, Map.of());
    }

    private String onAmbiguous(UUID sessionId, Map<String, String> slots) {
        String flag = slots.get(NluExtractor.SLOT_LLM_UNAVAILABLE);
        if (flag != null && flag.startsWith("true")) {
            // Модель недоступна: честно сообщаем КОНКРЕТНУЮ причину (без сырых
            // HTTP-кодов), ничего не выдумываем (инвариант 2). Полная причина —
            // в трейсе (slot system.llmUnavailable) и логе.
            String reason = flag.length() > "true:".length()
                    ? flag.substring("true:".length()) : "";
            String hint = switch (reason) {
                case "MODEL_NOT_FOUND" -> "Модель не загружена в Ollama — загрузите её "
                        + "один раз командой `ollama pull qwen2.5:7b-instruct` и повторите.";
                case "TIMEOUT" -> "Локальная модель отвечает слишком долго (часто это "
                        + "холодный старт после простоя) — повторите запрос через минуту.";
                case "BAD_RESPONSE" -> "Модель вернула некорректный ответ — повторите "
                        + "запрос; если повторится, это сбой на нашей стороне.";
                default -> "Проблема на стороне сервера: сервис локальной модели "
                        + "не отвечает. Проверьте, что Ollama запущена, и повторите.";
            };
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.AMBIGUOUS.name(),
                    "Модель анализа недоступна: " + reason, null);
            return "Сейчас не могу разобрать сообщение. " + hint
                    + " Пока могу принять команды в явном виде: поиск, платёж, прогноз — "
                    + "напишите, что нужно, словами без деталей.";
        }
        sessions.update(sessionId, SessionState.AWAITING_CLARIFICATION, Intent.AMBIGUOUS.name(),
                "Уточните, пожалуйста, что именно нужно.", null);
        return "Я не уверен, что понял. Уточните, пожалуйста: поиск по транзакциям, "
                + "платёж контрагенту или прогноз движения денег?";
    }

    private String onExplain(UUID sessionId) {
        long step = trace.startStep(sessionId, Intent.EXPLAIN.name(), "explain.compose");
        try (TraceService.StepScope scope = trace.openStep(step)) {
            // Разбор собирается кодом из trace_evidence; модель лишь перефразирует.
            String text = explainer.explain(sessionId);
            trace.recordEvidence("explain.source", "trace_evidence", FactSource.API_FACT,
                    "session:" + sessionId);
            trace.finishStep(step, StepStatus.DONE);
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.EXPLAIN.name(), null, null);
            return text;
        }
    }

    // ==================== ретраи и трейс ====================

    /** 1 retry с backoff (§6): FAILED_RETRYABLE -> FAILED_FATAL в трейсе при повторном сбое. */
    private <T> CallResult<T> callWithRetry(UUID sessionId, Intent intent, String operation,
                                            Supplier<Envelope<T>> call) {
        long step = trace.startStep(sessionId, intent.name(), operation);
        return callWithRetry(sessionId, intent, operation, call, step);
    }

    private <T> CallResult<T> callWithRetry(UUID sessionId, Intent intent, String operation,
                                            Supplier<Envelope<T>> call, long step) {
        Envelope<T> first = runAttempt(step, call);
        if (first.status() != Envelope.Status.UPSTREAM_ERROR) {
            return new CallResult<>(first, step);
        }
        if (first.error() != null && !first.error().retryable()) {
            // Не-ретрабельные ошибки (CONFLICT, VALIDATION) — сразу отказ.
            return new CallResult<>(first, step);
        }
        trace.finishStep(step, StepStatus.FAILED_RETRYABLE);
        long retryStep = trace.startStep(sessionId, intent.name(), operation + ".retry");
        sleepBackoff();
        Envelope<T> second = runAttempt(retryStep, call);
        return new CallResult<>(second, retryStep);
    }

    private <T> Envelope<T> runAttempt(long stepId, Supplier<Envelope<T>> call) {
        try (TraceService.StepScope scope = trace.openStep(stepId)) {
            return call.get();
        }
    }

    private void sleepBackoff() {
        if (retry.getBackoff().isZero() || retry.getBackoff().isNegative()) {
            return;
        }
        try {
            Thread.sleep(retry.getBackoff().toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ==================== утилиты ====================

    private String slotOrDefault(IntentRequest request, String slot, String defaultValue,
                                 UUID sessionId, Intent intent) {
        String value = request.slots().get(slot);
        if (value != null && !value.isBlank()) {
            return value;
        }
        try (TraceService.StepScope scope = trace.openStep(trace.startStep(sessionId, intent.name(), "assumption"))) {
            trace.recordEvidence(slot, defaultValue, FactSource.ASSUMPTION, "rule:default");
        }
        return defaultValue;
    }

    private String apiOrigin(String operation) {
        return "api_call:" + operation + ":" + trace.lastApiCallId();
    }

    private String messageOrigin(long userMessageId) {
        return "message:" + userMessageId;
    }

    private Instant parseInstant(String raw, Instant fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException e) {
            return fallback;
        }
    }

    private Long parseLongOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        // Суммы приходят из свободного текста («1 200,50 руб»): берём только цифры.
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String formatMoney(long minor, String currency) {
        long whole = minor / 100;
        long cents = minor % 100;
        StringBuilder digits = new StringBuilder(String.valueOf(whole));
        for (int i = digits.length() - 3; i > 0; i -= 3) {
            digits.insert(i, ' ');
        }
        return digits + "," + String.format("%02d", cents) + " " + currency;
    }
}
