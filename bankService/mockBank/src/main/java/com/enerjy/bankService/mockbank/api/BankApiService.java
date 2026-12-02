package com.enerjy.bankService.mockbank.api;

import com.enerjy.bankService.bank.api.BalanceDto;
import com.enerjy.bankService.bank.api.ClientDto;
import com.enerjy.bankService.bank.api.CounterpartyDto;
import com.enerjy.bankService.bank.api.CreateDocumentRequest;
import com.enerjy.bankService.bank.api.DocumentDto;
import com.enerjy.bankService.bank.api.DocumentFilter;
import com.enerjy.bankService.bank.api.DocumentIdResponse;
import com.enerjy.bankService.bank.api.PatchDocumentRequest;
import com.enerjy.bankService.bank.api.SignDocumentRequest;
import com.enerjy.bankService.bank.api.UniversalSearchRequest;
import com.enerjy.bankService.bank.api.UniversalSearchResponse;
import com.enerjy.bankService.mockbank.MockBankProperties;
import com.enerjy.bankService.mockbank.MockModeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Новый API банка (архив): клиенты, контрагенты, баланс, документы.
 *
 * <p>Статусный цикл: Черновик (17000) → Принят банком (17020) → Исполнен (17041)
 * либо Отклонен (17040, админ-эндпоинт). PATCH — только черновик; sign — только
 * черновик/принятый, повторный sign исполненного → 409 CONFLICT. Идемпотентность
 * по {@code X-Idempotency-Key}: тот же ключ → тот же ответ, без второго эффекта.</p>
 *
 * <p>Режимы сбоев mockbank.mode/per-operation сохранены: HAPPY/EMPTY/ERROR500/FLAKY,
 * latency. EMPTY осмыслен для списков (пустой массив).</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BankApiService {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final DateTimeFormatter DOC_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private static final Set<String> ATTRIBUTE_NAMES = Set.of(
            "PAYMENT_TYPE", "PAYMENT_URGENCY", "CHARGES_TYPE",
            "COMMON_COLUMNS_DOC_DATE", "COMMON_COLUMNS_DOC_NUMBER",
            "COMMON_COLUMNS_CUSTOMER_ACCOUNT", "COMMON_COLUMNS_CUSTOMER_CURRENCY_CODE",
            "COMMON_COLUMNS_CUSTOMER_UNP", "COMMON_COLUMNS_AMOUNT", "PAYMENT_PURPOSE",
            "COMMON_COLUMNS_CONTRAGENT", "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER",
            "COMMON_COLUMNS_CONTRAGENT_ACCOUNT", "CONTRAGENT_BANK_NAME",
            "COMMON_COLUMNS_CONTRAGENT_BANK_BIC", "COMMON_COLUMNS_CONTRAGENT_BANK_COUNTRY_CODE",
            "COMMON_COLUMNS_DATE_RECEIVED", "COMMON_COLUMNS_DATE_EXECUTION",
            "COMMON_COLUMNS_DOC_REFERENCE");

    /** Реквизиты, без которых подписывать документ нельзя (422). */
    private static final List<String> REQUIRED_FOR_SIGN = List.of(
            "COMMON_COLUMNS_CUSTOMER_UNP", "COMMON_COLUMNS_CUSTOMER_ACCOUNT",
            "COMMON_COLUMNS_CONTRAGENT", "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER",
            "COMMON_COLUMNS_CONTRAGENT_ACCOUNT", "COMMON_COLUMNS_CONTRAGENT_BANK_BIC",
            "COMMON_COLUMNS_AMOUNT", "COMMON_COLUMNS_DOC_DATE", "COMMON_COLUMNS_DOC_NUMBER",
            "PAYMENT_PURPOSE");

    private final BankApiRepository repo;
    private final MockModeService mode;

    // ==================== чтение ====================

    public ClientDto getClient(long clientId) {
        guard("bankapi.clients.get");
        return repo.findClient(clientId)
                .orElseThrow(() -> BankApiException.notFound("CLIENT_NOT_FOUND",
                        "Клиент не найден: " + clientId));
    }

    public List<CounterpartyDto> getCounterparties(long clientId, String unp, String name) {
        guard("bankapi.counterparties.list");
        repo.findClient(clientId).orElseThrow(() -> BankApiException.notFound("CLIENT_NOT_FOUND",
                "Клиент не найден: " + clientId));
        if (mode.modeFor("bankapi.counterparties.list") == MockBankProperties.Mode.EMPTY) {
            return List.of();
        }
        return repo.findCounterparties(clientId, unp, name);
    }

    public BalanceDto getBalance(String accountNumber) {
        guard("bankapi.balance.get");
        return repo.findBalance(accountNumber)
                .orElseThrow(() -> BankApiException.notFound("ACCOUNT_NOT_FOUND",
                        "Счёт не найден: " + accountNumber));
    }

    public List<DocumentDto> getDocuments(long clientId, DocumentFilter filter) {
        guard("bankapi.documents.list");
        repo.findClient(clientId).orElseThrow(() -> BankApiException.notFound("CLIENT_NOT_FOUND",
                "Клиент не найден: " + clientId));
        if (mode.modeFor("bankapi.documents.list") == MockBankProperties.Mode.EMPTY) {
            return List.of();
        }
        return repo.findDocuments(clientId, filter);
    }

    // ==================== создание ====================

    @Transactional
    public DocumentIdResponse createDocument(long clientId, CreateDocumentRequest request,
                                             String idempotencyKey) {
        guard("bankapi.documents.create");
        requireIdempotencyKey(idempotencyKey);
        repo.findClient(clientId).orElseThrow(() -> BankApiException.notFound("CLIENT_NOT_FOUND",
                "Клиент не найден: " + clientId));
        validateCreate(request);

        var stored = repo.findIdempotent(idempotencyKey);
        if (stored.isPresent()) {
            if (!"create".equals(stored.get().operation())) {
                throw BankApiException.conflict("IDEMPOTENCY_CONFLICT",
                        "Ключ идемпотентности уже использован другой операцией");
            }
            return MAPPER.readValue(stored.get().response(), DocumentIdResponse.class);
        }

        long id = repo.nextDocumentId();
        repo.insertNewDocument(id, clientId, request.docType(), BankApiRepository.Statuses.DRAFT,
                request.customerCreatorId(), request.serviceType(), List.of());
        DocumentIdResponse response = new DocumentIdResponse(id);
        repo.storeIdempotent(idempotencyKey, "create", id, MAPPER.writeValueAsString(response));
        log.info("Мок-банк API: создан документ {} клиента {}", id, clientId);
        return response;
    }

    private void validateCreate(CreateDocumentRequest request) {
        if (request == null || !"PAYDOCBY".equals(request.docType())) {
            throw BankApiException.badRequest("VALIDATION_ERROR", "docType поддерживается только PAYDOCBY");
        }
        if (!"MOBILE_CLIENT".equals(request.serviceType())
                && !"INTERNET_CLIENT".equals(request.serviceType())) {
            throw BankApiException.badRequest("VALIDATION_ERROR",
                    "serviceType должен быть MOBILE_CLIENT или INTERNET_CLIENT");
        }
        if (request.customerCreatorId() <= 0) {
            throw BankApiException.badRequest("VALIDATION_ERROR", "customerCreatorId обязателен");
        }
    }

    // ==================== изменение черновика ====================

    @Transactional
    public DocumentDto patchDocument(long clientId, long documentId, PatchDocumentRequest request) {
        guard("bankapi.documents.patch");
        DocumentDto document = repo.findDocument(clientId, documentId)
                .orElseThrow(() -> BankApiException.notFound("DOCUMENT_NOT_FOUND",
                        "Документ не найден: " + documentId));
        if (document.status().id() != 17000) {
            throw BankApiException.conflict("DOCUMENT_NOT_EDITABLE",
                    "Редактировать можно только черновик (текущий статус: "
                            + document.status().name() + ")");
        }
        if (request == null || (request.attributes() == null && request.isFavorite() == null)) {
            throw BankApiException.badRequest("VALIDATION_ERROR",
                    "Нужен хотя бы один из параметров: attributes, isFavorite");
        }

        List<DocumentDto.Attribute> merged = mergeAttributes(document.attributes(),
                request.attributes() == null ? List.of() : request.attributes());
        repo.updateAttributes(documentId, merged, request.isFavorite());
        return repo.findDocument(clientId, documentId).orElseThrow();
    }

    /** Слить атрибуты по enumName, сохранив порядок исходных и добавив новые. */
    private List<DocumentDto.Attribute> mergeAttributes(List<DocumentDto.Attribute> existing,
                                                        List<DocumentDto.Attribute> incoming) {
        Map<String, String> values = new LinkedHashMap<>();
        if (existing != null) {
            existing.forEach(a -> values.put(a.enumName(), a.value()));
        }
        for (DocumentDto.Attribute attribute : incoming) {
            if (attribute.enumName() == null || !ATTRIBUTE_NAMES.contains(attribute.enumName())) {
                throw BankApiException.badRequest("VALIDATION_ERROR",
                        "Неизвестный реквизит: " + attribute.enumName());
            }
            validateAttributeValue(attribute);
            values.put(attribute.enumName(), attribute.value());
        }
        List<DocumentDto.Attribute> merged = new ArrayList<>();
        values.forEach((name, value) -> merged.add(new DocumentDto.Attribute(name, value)));
        return merged;
    }

    private void validateAttributeValue(DocumentDto.Attribute attribute) {
        String value = attribute.value();
        if (value == null || value.isBlank()) {
            return;
        }
        switch (attribute.enumName()) {
            case "COMMON_COLUMNS_DOC_DATE" -> {
                try {
                    LocalDate.parse(value, DOC_DATE);
                } catch (DateTimeParseException e) {
                    throw BankApiException.unprocessable("VALIDATION_ERROR",
                            "COMMON_COLUMNS_DOC_DATE должен быть в формате dd.MM.yyyy");
                }
            }
            case "COMMON_COLUMNS_AMOUNT" -> {
                if (!value.matches("^[0-9]+\\.[0-9]{2}$")) {
                    throw BankApiException.unprocessable("VALIDATION_ERROR",
                            "COMMON_COLUMNS_AMOUNT должен быть положительным числом с 2 знаками");
                }
            }
            case "COMMON_COLUMNS_CUSTOMER_ACCOUNT", "COMMON_COLUMNS_CONTRAGENT_ACCOUNT" -> {
                if (value.length() != 28) {
                    throw BankApiException.unprocessable("VALIDATION_ERROR",
                            attribute.enumName() + " должен быть IBAN из 28 символов");
                }
            }
            default -> {
                // остальные реквизиты — свободный текст
            }
        }
    }

    // ==================== подписание ====================

    @Transactional
    public DocumentDto signDocument(long clientId, long documentId, SignDocumentRequest request,
                                    String idempotencyKey) {
        guard("bankapi.documents.sign");
        requireIdempotencyKey(idempotencyKey);
        DocumentDto document = repo.findDocument(clientId, documentId)
                .orElseThrow(() -> BankApiException.notFound("DOCUMENT_NOT_FOUND",
                        "Документ не найден: " + documentId));
        validateSign(request);

        var stored = repo.findIdempotent(idempotencyKey);
        if (stored.isPresent()) {
            if (!"sign".equals(stored.get().operation())
                    || stored.get().documentId() == null
                    || stored.get().documentId() != documentId) {
                throw BankApiException.conflict("IDEMPOTENCY_CONFLICT",
                        "Ключ идемпотентности уже использован другой операцией");
            }
            return MAPPER.readValue(stored.get().response(), DocumentDto.class);
        }

        if (document.status().id() == 17041) {
            throw BankApiException.conflict("DOCUMENT_ALREADY_EXECUTED",
                    "Документ уже исполнен — повторное подписание невозможно");
        }
        if (document.status().id() == 17040) {
            throw BankApiException.conflict("DOCUMENT_REJECTED",
                    "Документ отклонён банком — подписание невозможно");
        }
        if (document.status().id() != 17000 && document.status().id() != 17020) {
            throw BankApiException.conflict("DOCUMENT_NOT_SIGNABLE",
                    "Документ в статусе '" + document.status().name() + "' нельзя подписать");
        }
        List<String> missing = REQUIRED_FOR_SIGN.stream()
                .filter(name -> {
                    String value = document.attribute(name);
                    return value == null || value.isBlank();
                })
                .toList();
        if (!missing.isEmpty()) {
            throw BankApiException.unprocessable("DOCUMENT_INCOMPLETE",
                    "Не заполнены обязательные реквизиты: " + String.join(", ", missing));
        }

        // Цепочка архива: подпись → Принят банком → Исполнен (ADR-14).
        repo.updateStatus(documentId, BankApiRepository.Statuses.ACCEPTED, "подписан клиентом");
        repo.updateStatus(documentId, BankApiRepository.Statuses.EXECUTED, "исполнен банком");
        DocumentDto executed = repo.findDocument(clientId, documentId).orElseThrow();
        repo.storeIdempotent(idempotencyKey, "sign", documentId, MAPPER.writeValueAsString(executed));
        log.info("Мок-банк API: документ {} подписан и исполнен", documentId);
        return executed;
    }

    private void validateSign(SignDocumentRequest request) {
        if (request == null || request.signerId() <= 0) {
            throw BankApiException.badRequest("VALIDATION_ERROR", "signerId обязателен");
        }
        if (!"GOS_ECP".equals(request.signType()) && !"OTP_SMS".equals(request.signType())) {
            throw BankApiException.badRequest("VALIDATION_ERROR",
                    "signType должен быть GOS_ECP или OTP_SMS");
        }
        if (request.signature() == null || request.signature().isBlank()) {
            throw BankApiException.badRequest("VALIDATION_ERROR", "signature обязательна");
        }
    }

    // ==================== универсальный поиск (ADR-17) ====================

    /**
     * Нечёткий поиск по неполному запросу: ILIKE '%…%' в SQL по колонкам и
     * значениям JSONB attributes. Пустой q → 400 в формате архива; режимы
     * сбоев сохранены (EMPTY → пустой список, ERROR500/FLAKY → 500).
     */
    public UniversalSearchResponse search(UniversalSearchRequest request) {
        if (request == null || request.q() == null || request.q().isBlank()) {
            throw BankApiException.badRequest("VALIDATION_ERROR",
                    "q обязателен: непустая строка до 256 символов");
        }
        guard("bankapi.search");
        if (mode.modeFor("bankapi.search") == MockBankProperties.Mode.EMPTY) {
            return UniversalSearchResponse.empty();
        }
        Set<String> types = request.effectiveTypes();
        int limit = request.effectiveLimit();
        String pattern = likePattern(request.q().trim());
        List<UniversalSearchResponse.Match> matches = new ArrayList<>();
        if (types.contains(UniversalSearchRequest.TYPE_DOCUMENT)) {
            matches.addAll(repo.searchDocuments(pattern, limit));
        }
        if (types.contains(UniversalSearchRequest.TYPE_COUNTERPARTY)) {
            matches.addAll(repo.searchCounterparties(pattern, limit));
        }
        if (types.contains(UniversalSearchRequest.TYPE_CLIENT)) {
            matches.addAll(repo.searchClients(pattern, limit));
        }
        if (types.contains(UniversalSearchRequest.TYPE_ACCOUNT)) {
            matches.addAll(repo.searchAccounts(pattern, limit));
        }
        if (matches.size() > limit) {
            matches = matches.subList(0, limit);
        }
        return new UniversalSearchResponse(matches);
    }

    /** '%…%' с экранированием % _ \ внутри запроса пользователя. */
    private static String likePattern(String q) {
        String escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    // ==================== админ: отклонение ====================

    @Transactional
    public DocumentDto rejectDocument(long documentId) {
        DocumentDto document = repo.findDocumentById(documentId)
                .orElseThrow(() -> BankApiException.notFound("DOCUMENT_NOT_FOUND",
                        "Документ не найден: " + documentId));
        if (document.status().id() == 17041 || document.status().id() == 17040) {
            throw BankApiException.conflict("DOCUMENT_FINAL",
                    "Документ уже в финальном статусе: " + document.status().name());
        }
        repo.updateStatus(documentId, BankApiRepository.Statuses.REJECTED, "отклонен банком (админ)");
        return repo.findDocumentById(documentId).orElseThrow();
    }

    // ==================== режимы/служебное ====================

    private void guard(String operation) {
        sleep(mode.latency());
        if (mode.shouldFail(operation)) {
            throw new BankApiException(500, "INTERNAL_ERROR",
                    "Мок-банк: режим сбоя для операции " + operation);
        }
    }

    private void requireIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            throw BankApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED",
                    "Заголовок X-Idempotency-Key обязателен");
        }
    }

    private void sleep(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            return;
        }
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
