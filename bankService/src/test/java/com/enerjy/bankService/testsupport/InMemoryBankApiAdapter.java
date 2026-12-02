package com.enerjy.bankService.testsupport;

import com.enerjy.bankService.bank.api.BalanceDto;
import com.enerjy.bankService.bank.api.BankApiDataset;
import com.enerjy.bankService.bank.api.BankApiError;
import com.enerjy.bankService.bank.api.BankApiPort;
import com.enerjy.bankService.bank.api.BankApiResult;
import com.enerjy.bankService.bank.api.ClientDto;
import com.enerjy.bankService.bank.api.CounterpartyDto;
import com.enerjy.bankService.bank.api.CreateDocumentRequest;
import com.enerjy.bankService.bank.api.DocumentDto;
import com.enerjy.bankService.bank.api.DocumentFilter;
import com.enerjy.bankService.bank.api.DocumentIdResponse;
import com.enerjy.bankService.bank.api.PatchDocumentRequest;
import com.enerjy.bankService.bank.api.SignDocumentRequest;
import com.enerjy.bankService.bank.api.UniversalSearchMatches;
import com.enerjy.bankService.bank.api.UniversalSearchRequest;
import com.enerjy.bankService.bank.api.UniversalSearchResponse;
import com.enerjy.bankService.trace.TraceSink;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory {@link BankApiPort} для тестов bankService (Stage 5 D): та же
 * семантика, что у мок-банка (ADR-14) — статусный цикл, идемпотентность,
 * 404/409/422 и инъекция сбоя 500 для проверки ретраев.
 *
 * <p>Читает тот же {@link BankApiDataset}, что и мок-банк (fixtures + ×10).
 * Созданные документы хранятся в памяти. Каждый вызов пишется в
 * {@code trace_api_call} через {@link TraceSink} (как настоящий адаптер), чтобы
 * проверки D+ видели подпись только в истории с явным «да».</p>
 */
public final class InMemoryBankApiAdapter implements BankApiPort {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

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

    private static final List<String> REQUIRED_FOR_SIGN = List.of(
            "COMMON_COLUMNS_CUSTOMER_UNP", "COMMON_COLUMNS_CUSTOMER_ACCOUNT",
            "COMMON_COLUMNS_CONTRAGENT", "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER",
            "COMMON_COLUMNS_CONTRAGENT_ACCOUNT", "COMMON_COLUMNS_CONTRAGENT_BANK_BIC",
            "COMMON_COLUMNS_AMOUNT", "COMMON_COLUMNS_DOC_DATE", "COMMON_COLUMNS_DOC_NUMBER",
            "PAYMENT_PURPOSE");

    public static final DocumentDto.Status DRAFT = new DocumentDto.Status(17000, "Черновик",
            "Черновик документа", "draft", "grey");
    public static final DocumentDto.Status ACCEPTED = new DocumentDto.Status(17020, "Принят банком",
            "Документ принят банком", "accepted", "blue");
    public static final DocumentDto.Status REJECTED = new DocumentDto.Status(17040, "Отклонен",
            "Документ отклонён банком", "rejected", "red");
    public static final DocumentDto.Status EXECUTED = new DocumentDto.Status(17041, "Исполнен",
            "Документ исполнен", "executed", "green");

    private final BankApiDataset dataset;
    private final TraceSink trace;
    private final Map<Long, DocumentDto> created = new ConcurrentHashMap<>();
    private final Map<Long, Long> createdOwners = new ConcurrentHashMap<>();
    private final Map<String, Stored> idempotency = new ConcurrentHashMap<>();
    private final Map<String, Integer> failCounts = new ConcurrentHashMap<>();
    private final Set<String> failAlways = ConcurrentHashMap.newKeySet();
    private final AtomicLong sequence = new AtomicLong(90_000_001L);

    public InMemoryBankApiAdapter(BankApiDataset dataset) {
        this(dataset, null);
    }

    public InMemoryBankApiAdapter(BankApiDataset dataset, TraceSink trace) {
        this.dataset = dataset;
        this.trace = trace;
    }

    private record Stored(String operation, long documentId, Object response) {
    }

    // ==================== инъекция сбоев (ретраи) ====================

    /** Следующие {@code times} вызовов операции вернут 500. */
    public void failNext(String operation, int times) {
        failCounts.put(operation, times);
    }

    /** Все вызовы операции возвращают 500. */
    public void failAlways(String operation) {
        failAlways.add(operation);
    }

    public void resetFailures() {
        failCounts.clear();
        failAlways.clear();
    }

    private boolean failing(String operation) {
        if (failAlways.contains(operation)) {
            return true;
        }
        Integer remaining = failCounts.get(operation);
        if (remaining == null || remaining <= 0) {
            return false;
        }
        if (remaining == 1) {
            failCounts.remove(operation);
        } else {
            failCounts.put(operation, remaining - 1);
        }
        return true;
    }

    // ==================== чтение ====================

    @Override
    public BankApiResult<ClientDto> getClient(long clientId) {
        BankApiResult<ClientDto> result;
        if (failing(OP_CLIENT_GET)) {
            result = error(500, "INTERNAL_ERROR");
        } else {
            result = dataset.client(clientId)
                    .map(BankApiResult::ok)
                    .orElseGet(() -> error(404, "CLIENT_NOT_FOUND"));
        }
        return record(OP_CLIENT_GET, null, result);
    }

    @Override
    public BankApiResult<List<CounterpartyDto>> getCounterparties(long clientId, String unp,
                                                                  String name) {
        BankApiResult<List<CounterpartyDto>> result;
        if (failing(OP_COUNTERPARTIES)) {
            result = error(500, "INTERNAL_ERROR");
        } else if (dataset.client(clientId).isEmpty()) {
            result = error(404, "CLIENT_NOT_FOUND");
        } else {
            result = BankApiResult.ok(dataset.counterparties(clientId, unp, name));
        }
        return record(OP_COUNTERPARTIES, Map.of("clientId", clientId,
                "unp", String.valueOf(unp), "name", String.valueOf(name)), result);
    }

    @Override
    public BankApiResult<BalanceDto> getBalance(String accountNumber) {
        BankApiResult<BalanceDto> result;
        if (failing(OP_BALANCE)) {
            result = error(500, "INTERNAL_ERROR");
        } else {
            result = dataset.balance(accountNumber)
                    .map(BankApiResult::ok)
                    .orElseGet(() -> error(404, "ACCOUNT_NOT_FOUND"));
        }
        return record(OP_BALANCE, Map.of("accountNumber", accountNumber), result);
    }

    @Override
    public BankApiResult<List<DocumentDto>> getDocuments(long clientId, DocumentFilter filter) {
        BankApiResult<List<DocumentDto>> result;
        if (failing(OP_DOCUMENTS)) {
            result = error(500, "INTERNAL_ERROR");
        } else if (dataset.client(clientId).isEmpty()) {
            result = error(404, "CLIENT_NOT_FOUND");
        } else {
            List<DocumentDto> all = new ArrayList<>(dataset.documents(clientId));
            created.values().stream()
                    .filter(d -> documentClient(d.id()) == clientId)
                    .forEach(all::add);
            List<DocumentDto> matched = all.stream()
                    .filter(d -> filter.docType() == null || filter.docType().isBlank()
                            || filter.docType().equals(d.docType()))
                    .filter(d -> filter.statusId() == null || filter.statusId() == d.status().id())
                    .filter(d -> filter.isFavorite() == null || filter.isFavorite() == d.isFavorite())
                    .filter(d -> inPeriod(d, filter.dateFrom(), filter.dateTo()))
                    .sorted(Comparator.comparingLong(DocumentDto::id).reversed())
                    .toList();
            int limit = filter.limit() <= 0 ? 20 : Math.min(filter.limit(), 100);
            int from = Math.min(Math.max(0, filter.offset()), matched.size());
            int to = Math.min(from + limit, matched.size());
            result = BankApiResult.ok(matched.subList(from, to));
        }
        return record(OP_DOCUMENTS, Map.of("clientId", clientId,
                "statusId", String.valueOf(filter.statusId())), result);
    }

    // ==================== запись ====================

    @Override
    public BankApiResult<DocumentIdResponse> createDocument(long clientId,
                                                            CreateDocumentRequest request,
                                                            String idempotencyKey) {
        BankApiResult<DocumentIdResponse> result;
        if (failing(OP_DOCUMENT_CREATE)) {
            result = error(500, "INTERNAL_ERROR");
        } else if (idempotencyKey == null || idempotencyKey.isBlank()) {
            result = error(400, "IDEMPOTENCY_KEY_REQUIRED");
        } else if (dataset.client(clientId).isEmpty()) {
            result = error(404, "CLIENT_NOT_FOUND");
        } else if (request == null || !"PAYDOCBY".equals(request.docType())) {
            result = error(400, "VALIDATION_ERROR");
        } else {
            Stored stored = idempotency.get(idempotencyKey);
            if (stored != null) {
                result = "create".equals(stored.operation())
                        ? BankApiResult.created((DocumentIdResponse) stored.response())
                        : error(409, "IDEMPOTENCY_CONFLICT");
            } else {
                long id = sequence.getAndIncrement();
                DocumentDto document = new DocumentDto(id, request.docType(), List.of(), DRAFT,
                        request.customerCreatorId(), null, request.serviceType(), false);
                created.put(id, document);
                createdOwners.put(id, clientId);
                DocumentIdResponse response = new DocumentIdResponse(id);
                idempotency.put(idempotencyKey, new Stored("create", id, response));
                result = BankApiResult.created(response);
            }
        }
        return record(OP_DOCUMENT_CREATE, request, result);
    }

    @Override
    public BankApiResult<DocumentDto> patchDocument(long clientId, long documentId,
                                                    PatchDocumentRequest request) {
        BankApiResult<DocumentDto> result;
        if (failing(OP_DOCUMENT_PATCH)) {
            result = error(500, "INTERNAL_ERROR");
        } else {
            Optional<DocumentDto> found = findDocument(clientId, documentId);
            if (found.isEmpty()) {
                result = error(404, "DOCUMENT_NOT_FOUND");
            } else if (found.get().status().id() != 17000) {
                result = error(409, "DOCUMENT_NOT_EDITABLE");
            } else if (request == null
                    || (request.attributes() == null && request.isFavorite() == null)) {
                result = error(400, "VALIDATION_ERROR");
            } else {
                try {
                    List<DocumentDto.Attribute> merged = mergeAttributes(found.get().attributes(),
                            request.attributes() == null ? List.of() : request.attributes());
                    DocumentDto updated = found.get().withAttributes(merged, request.isFavorite());
                    created.put(documentId, updated);
                    result = BankApiResult.ok(updated);
                } catch (IllegalArgumentException e) {
                    result = error(422, "VALIDATION_ERROR");
                }
            }
        }
        return record(OP_DOCUMENT_PATCH, request, result);
    }

    @Override
    public BankApiResult<DocumentDto> signDocument(long clientId, long documentId,
                                                   SignDocumentRequest request,
                                                   String idempotencyKey) {
        BankApiResult<DocumentDto> result;
        if (failing(OP_DOCUMENT_SIGN)) {
            result = error(500, "INTERNAL_ERROR");
        } else if (idempotencyKey == null || idempotencyKey.isBlank()) {
            result = error(400, "IDEMPOTENCY_KEY_REQUIRED");
        } else {
            Optional<DocumentDto> found = findDocument(clientId, documentId);
            if (found.isEmpty()) {
                result = error(404, "DOCUMENT_NOT_FOUND");
            } else if (request == null || request.signerId() <= 0
                    || request.signature() == null || request.signature().isBlank()) {
                result = error(400, "VALIDATION_ERROR");
            } else {
                Stored stored = idempotency.get(idempotencyKey);
                DocumentDto document = found.get();
                if (stored != null) {
                    result = "sign".equals(stored.operation()) && stored.documentId() == documentId
                            ? BankApiResult.ok((DocumentDto) stored.response())
                            : error(409, "IDEMPOTENCY_CONFLICT");
                } else if (document.status().id() == 17041) {
                    result = error(409, "DOCUMENT_ALREADY_EXECUTED");
                } else if (document.status().id() == 17040) {
                    result = error(409, "DOCUMENT_REJECTED");
                } else if (document.status().id() != 17000 && document.status().id() != 17020) {
                    result = error(409, "DOCUMENT_NOT_SIGNABLE");
                } else if (REQUIRED_FOR_SIGN.stream().anyMatch(name ->
                        document.attribute(name) == null || document.attribute(name).isBlank())) {
                    result = error(422, "DOCUMENT_INCOMPLETE");
                } else {
                    DocumentDto executed = document.withStatus(EXECUTED);
                    created.put(documentId, executed);
                    idempotency.put(idempotencyKey, new Stored("sign", documentId, executed));
                    result = BankApiResult.ok(executed);
                }
            }
        }
        return record(OP_DOCUMENT_SIGN, request, result);
    }

    // ==================== нечёткий поиск (ADR-17) ====================

    @Override
    public BankApiResult<UniversalSearchResponse> universalSearch(UniversalSearchRequest request) {
        BankApiResult<UniversalSearchResponse> result;
        if (request == null || request.q() == null || request.q().isBlank()) {
            result = error(400, "VALIDATION_ERROR");
        } else if (failing(OP_UNIVERSAL_SEARCH)) {
            result = error(500, "INTERNAL_ERROR");
        } else {
            result = BankApiResult.ok(search(request));
        }
        return record(OP_UNIVERSAL_SEARCH, request, result);
    }

    private UniversalSearchResponse search(UniversalSearchRequest request) {
        String lower = request.q().trim().toLowerCase();
        Set<String> types = request.effectiveTypes();
        int limit = request.effectiveLimit();
        List<UniversalSearchResponse.Match> matches = new ArrayList<>();
        if (types.contains(UniversalSearchRequest.TYPE_DOCUMENT)) {
            List<DocumentDto> documents = new ArrayList<>(dataset.allDocuments());
            documents.addAll(created.values());
            documents.stream()
                    .sorted(Comparator.comparingLong(DocumentDto::id))
                    .filter(d -> UniversalSearchMatches.documentMatches(d, lower))
                    .limit(limit)
                    .map(UniversalSearchMatches::document)
                    .forEach(matches::add);
        }
        if (types.contains(UniversalSearchRequest.TYPE_COUNTERPARTY)) {
            dataset.allCounterparties().stream()
                    .sorted(Comparator.comparing(CounterpartyDto::counterpartyId)
                            .thenComparing(CounterpartyDto::account))
                    .filter(cp -> UniversalSearchMatches.counterpartyMatches(cp, lower))
                    .limit(limit)
                    .map(UniversalSearchMatches::counterparty)
                    .forEach(matches::add);
        }
        if (types.contains(UniversalSearchRequest.TYPE_CLIENT)) {
            dataset.allClients().stream()
                    .sorted(Comparator.comparingLong(ClientDto::id))
                    .filter(c -> UniversalSearchMatches.clientMatches(c, lower))
                    .limit(limit)
                    .map(UniversalSearchMatches::client)
                    .forEach(matches::add);
        }
        if (types.contains(UniversalSearchRequest.TYPE_ACCOUNT)) {
            Map<String, AccountRef> accounts = new LinkedHashMap<>();
            for (ClientDto client : dataset.allClients()) {
                if (client.accounts() == null) {
                    continue;
                }
                for (String account : client.accounts()) {
                    accounts.putIfAbsent(account, new AccountRef(account, client.id(), null));
                }
            }
            for (BalanceDto balance : dataset.allBalances()) {
                accounts.merge(balance.accountNumber(),
                        new AccountRef(balance.accountNumber(), balance.clientId(), balance),
                        (existing, incoming) -> existing.balance() != null ? existing : incoming);
            }
            accounts.values().stream()
                    .sorted(Comparator.comparing(AccountRef::accountNumber))
                    .filter(a -> UniversalSearchMatches.accountMatches(a.accountNumber(), lower))
                    .limit(limit)
                    .map(a -> UniversalSearchMatches.account(a.accountNumber(), a.clientId(),
                            a.balance()))
                    .forEach(matches::add);
        }
        List<UniversalSearchResponse.Match> trimmed =
                matches.size() > limit ? matches.subList(0, limit) : matches;
        return new UniversalSearchResponse(trimmed);
    }

    private record AccountRef(String accountNumber, long clientId, BalanceDto balance) {
    }

    // ==================== для проверок в тестах ====================

    /** Текущий статус созданного/сидированного документа. */
    public Optional<DocumentDto> document(long documentId) {
        DocumentDto local = created.get(documentId);
        if (local != null) {
            return Optional.of(local);
        }
        return dataset.allDocuments().stream()
                .filter(d -> d.id() == documentId)
                .findFirst();
    }

    public boolean isCreated(long documentId) {
        return created.containsKey(documentId);
    }

    // ==================== служебное ====================

    private <T> BankApiResult<T> record(String operation, Object request, BankApiResult<T> result) {
        if (trace == null) {
            return result;
        }
        String requestBody = request == null ? null : MAPPER.writeValueAsString(request);
        String responseBody = result.isOk()
                ? MAPPER.writeValueAsString(result.value())
                : "{\"code\":\"" + result.error().code() + "\"}";
        trace.recordApiCall(operation, requestBody, responseBody,
                result.isOk() ? "OK" : "UPSTREAM_ERROR",
                result.error() == null ? null : result.error().code(), true);
        return result;
    }

    private Optional<DocumentDto> findDocument(long clientId, long documentId) {
        DocumentDto local = created.get(documentId);
        if (local != null && documentClient(documentId) == clientId) {
            return Optional.of(local);
        }
        return dataset.documents(clientId).stream()
                .filter(d -> d.id() == documentId)
                .findFirst();
    }

    private long documentClient(long documentId) {
        Long owner = createdOwners.get(documentId);
        if (owner != null) {
            return owner;
        }
        return dataset.documentsByClient().entrySet().stream()
                .filter(e -> e.getValue().stream().anyMatch(d -> d.id() == documentId))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(-1L);
    }

    private static List<DocumentDto.Attribute> mergeAttributes(List<DocumentDto.Attribute> existing,
                                                               List<DocumentDto.Attribute> incoming) {
        Map<String, String> values = new LinkedHashMap<>();
        if (existing != null) {
            existing.forEach(a -> values.put(a.enumName(), a.value()));
        }
        for (DocumentDto.Attribute attribute : incoming) {
            if (attribute.enumName() == null || !ATTRIBUTE_NAMES.contains(attribute.enumName())) {
                throw new IllegalArgumentException("unknown attribute " + attribute.enumName());
            }
            validateValue(attribute);
            values.put(attribute.enumName(), attribute.value());
        }
        List<DocumentDto.Attribute> merged = new ArrayList<>();
        values.forEach((name, value) -> merged.add(new DocumentDto.Attribute(name, value)));
        return merged;
    }

    private static void validateValue(DocumentDto.Attribute attribute) {
        String value = attribute.value();
        if (value == null || value.isBlank()) {
            return;
        }
        switch (attribute.enumName()) {
            case "COMMON_COLUMNS_DOC_DATE" -> {
                try {
                    LocalDate.parse(value, BankApiDataset.DOC_DATE);
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("bad date");
                }
            }
            case "COMMON_COLUMNS_AMOUNT" -> {
                if (!value.matches("^[0-9]+\\.[0-9]{2}$")) {
                    throw new IllegalArgumentException("bad amount");
                }
            }
            case "COMMON_COLUMNS_CUSTOMER_ACCOUNT", "COMMON_COLUMNS_CONTRAGENT_ACCOUNT" -> {
                if (value.length() != 28) {
                    throw new IllegalArgumentException("bad iban");
                }
            }
            default -> {
            }
        }
    }

    private static boolean inPeriod(DocumentDto document, LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return true;
        }
        String raw = document.attribute("COMMON_COLUMNS_DOC_DATE");
        if (raw == null) {
            return false;
        }
        try {
            LocalDate date = LocalDate.parse(raw, BankApiDataset.DOC_DATE);
            return (from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to));
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private static <T> BankApiResult<T> error(int status, String code) {
        return new BankApiResult<>(null, BankApiError.of(status, code, message(code)), status);
    }

    private static String message(String code) {
        return switch (code) {
            case "CLIENT_NOT_FOUND" -> "Клиент не найден";
            case "ACCOUNT_NOT_FOUND" -> "Счёт не найден";
            case "DOCUMENT_NOT_FOUND" -> "Документ не найден";
            case "DOCUMENT_NOT_EDITABLE" -> "Редактировать можно только черновик";
            case "DOCUMENT_ALREADY_EXECUTED" -> "Документ уже исполнен";
            case "DOCUMENT_REJECTED" -> "Документ отклонён банком";
            case "DOCUMENT_NOT_SIGNABLE" -> "Документ нельзя подписать в текущем статусе";
            case "DOCUMENT_INCOMPLETE" -> "Не заполнены обязательные реквизиты";
            case "IDEMPOTENCY_KEY_REQUIRED" -> "Заголовок X-Idempotency-Key обязателен";
            case "IDEMPOTENCY_CONFLICT" -> "Ключ идемпотентности уже использован";
            case "VALIDATION_ERROR" -> "Некорректные данные";
            default -> "Внутренняя ошибка";
        };
    }
}
