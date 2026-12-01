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
import com.enerjy.bankService.agent.forecast.ForecastCalculator;
import com.enerjy.bankService.agent.llm.LlmClient;
import com.enerjy.bankService.agent.llm.PromptTemplates;
import com.enerjy.bankService.agent.cache.CacheMetrics;
import com.enerjy.bankService.agent.cache.NluCache;
import com.enerjy.bankService.agent.cache.NluValidator;
import com.enerjy.bankService.agent.nlu.NluExtractor;
import com.enerjy.bankService.agent.nlu.NluNormalizer;
import com.enerjy.bankService.trace.FactSource;
import com.enerjy.bankService.trace.StepStatus;
import com.enerjy.bankService.trace.TraceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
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

    /** Полный конструктор Spring (Wave 5, Stage 2–4): + LLM-валидатор и метрики кэша. */
    @Autowired
    public AgentOrchestrator(BankPort bank, TraceService trace, SessionRepository sessions,
                             PaymentRepository payments, RetryProperties retry,
                             NluExtractor nlu, LlmClient llm, PromptTemplates prompts,
                             NluCache cache, NluValidator validator, CacheMetrics metrics) {
        this.bank = bank;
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
        UUID sessionId = sessions.getOrCreate(channel, externalChatId);
        long userMessageId = sessions.addMessage(sessionId, "user", request.rawText(), null);
        return dispatch(sessionId, request, userMessageId);
    }

    /**
     * Обработать СВОБОДНЫЙ ТЕКСТ (Wave 3): сессия, NLU/Extractor (модель),
     * затем детерминированный автомат. Вызывается из AgentMessageHandler.
     */
    public String handleText(String channel, String externalChatId, String text) {
        UUID sessionId = sessions.getOrCreate(channel, externalChatId);
        long userMessageId = sessions.addMessage(sessionId, "user", text, null);
        IntentRequest request = classify(sessionId, userMessageId, text, externalChatId);
        return dispatch(sessionId, request, userMessageId);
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
                trace.recordEvidence("slot." + e.getKey(), e.getValue(),
                        FactSource.USER_INPUT, messageOrigin(userMessageId));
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
            trace.recordEvidence("slot." + e.getKey(), e.getValue(),
                    FactSource.USER_INPUT, messageOrigin(userMessageId));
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

    /** Детерминированный автомат поверх готового intent (общий для handle/handleText). */
    private String dispatch(UUID sessionId, IntentRequest request, long userMessageId) {
        String reply;
        try {
            reply = switch (request.intent()) {
                case SEARCH_TXNS -> onSearch(sessionId, request);
                case CREATE_PAYMENT -> onCreatePayment(sessionId, request, userMessageId);
                case CONFIRM_PAYMENT -> onConfirmPayment(sessionId, request, userMessageId);
                case CANCEL_PAYMENT -> onCancelPayment(sessionId, userMessageId);
                case FORECAST -> onForecast(sessionId, request);
                case AMBIGUOUS -> onAmbiguous(sessionId, request.slots());
                case EXPLAIN -> onExplain(sessionId);
                case SMALL_TALK -> "Здравствуйте! Я помогаю предпринимателю: поиск по транзакциям, "
                        + "платёж контрагенту и прогноз денежного потока. Что нужно?";
                case OUT_OF_SCOPE -> "Это вне моих возможностей. Могу: искать транзакции, "
                        + "готовить и подтверждать платежи, строить прогноз движения денег.";
            };
        } catch (Exception e) {
            log.error("Сбой оркестратора на intent {}", request.intent(), e);
            reply = "Внутренняя ошибка агента, попробуйте ещё раз.";
        }
        sessions.addMessage(sessionId, "agent", reply, null);
        return reply;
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
        sb.append("Первые строки:\n");
        payload.items().stream().limit(5).forEach(t -> sb.append(
                "• %s — %s: %s%s\n".formatted(
                        t.ts().toString().substring(0, 10),
                        t.counterpartyName(),
                        t.direction() == com.enerjy.bankService.bank.TransactionDto.Direction.IN ? "+" : "−",
                        formatMoney(t.amountMinor(), t.currency()))));
        if (payload.totalElements() > payload.items().size()) {
            sb.append("… и ещё ").append(payload.totalElements() - payload.items().size()).append(" шт.");
        }
        return sb.toString();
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
            return "Подтвердите однозначно: «да» — отправить платёж, «нет» — отменить.";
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
            // Модель недоступна: честно сообщаем, ничего не выдумываем (инвариант 2).
            sessions.update(sessionId, SessionState.AWAITING_INTENT, Intent.AMBIGUOUS.name(),
                    "Модель анализа недоступна.", null);
            return "Сейчас не могу разобрать сообщение: локальная модель анализа недоступна "
                    + "(проверьте сервис Ollama). Ничего не выдумываю. Пока могу принять команды "
                    + "в явном виде: поиск, платёж, прогноз — напишите, что нужно, словами без деталей.";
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
