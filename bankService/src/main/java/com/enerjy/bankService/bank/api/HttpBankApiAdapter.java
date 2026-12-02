package com.enerjy.bankService.bank.api;

import com.enerjy.bankService.bank.ContractValidator;
import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.http.MockBankProperties;
import com.enerjy.bankService.trace.TraceSink;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * {@link BankApiPort} поверх HTTP к мок-банку (новый API архива, ADR-12).
 *
 * <p>Ошибки не бросаются: сеть/таймаут/5xx → {@link BankApiResult#error} с
 * {@code retryable=true}; 4xx → сразу неретрабельный отказ. Каждый вызов
 * пишется в trace_api_call. Ответы валидируются по JSON Schema из
 * {@code contracts/bank-api/schemas}.</p>
 */
@Slf4j
@Component
public class HttpBankApiAdapter implements BankApiPort {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final TypeReference<ClientDto> CLIENT = new TypeReference<>() {
    };
    private static final TypeReference<List<CounterpartyDto>> COUNTERPARTIES = new TypeReference<>() {
    };
    private static final TypeReference<BalanceDto> BALANCE = new TypeReference<>() {
    };
    private static final TypeReference<List<DocumentDto>> DOCUMENTS = new TypeReference<>() {
    };
    private static final TypeReference<DocumentIdResponse> DOCUMENT_ID = new TypeReference<>() {
    };
    private static final TypeReference<DocumentDto> DOCUMENT = new TypeReference<>() {
    };
    private static final TypeReference<UniversalSearchResponse> UNIVERSAL_SEARCH =
            new TypeReference<>() {
    };

    private final MockBankProperties props;
    private final Contracts contracts;
    private final TraceSink trace;
    private final HttpClient http;

    public HttpBankApiAdapter(MockBankProperties props, Contracts contracts, TraceSink trace) {
        this.props = props;
        this.contracts = contracts;
        this.trace = trace;
        this.http = HttpClient.newBuilder().connectTimeout(props.getTimeout()).build();
    }

    @Override
    public BankApiResult<ClientDto> getClient(long clientId) {
        return call(OP_CLIENT_GET, "GET", "/api/v1/clients/" + clientId,
                null, null, "client.schema.json", CLIENT);
    }

    @Override
    public BankApiResult<List<CounterpartyDto>> getCounterparties(long clientId, String unp, String name) {
        StringBuilder path = new StringBuilder("/api/v1/clients/").append(clientId).append("/counterparties");
        String query = query(param("unp", unp), param("name", name));
        if (!query.isEmpty()) {
            path.append('?').append(query);
        }
        return call(OP_COUNTERPARTIES, "GET", path.toString(), null, null,
                "counterparties-list.schema.json", COUNTERPARTIES);
    }

    @Override
    public BankApiResult<BalanceDto> getBalance(String accountNumber) {
        return call(OP_BALANCE, "GET", "/api/v1/accounts/" + accountNumber + "/balance",
                null, null, "balance.schema.json", BALANCE);
    }

    @Override
    public BankApiResult<List<DocumentDto>> getDocuments(long clientId, DocumentFilter filter) {
        StringBuilder path = new StringBuilder("/api/v1/clients/").append(clientId).append("/documents");
        String query = query(
                param("docType", filter.docType()),
                param("statusId", filter.statusId() == null ? null : String.valueOf(filter.statusId())),
                param("dateFrom", filter.dateFrom() == null ? null : filter.dateFrom().toString()),
                param("dateTo", filter.dateTo() == null ? null : filter.dateTo().toString()),
                param("isFavorite", filter.isFavorite() == null ? null : String.valueOf(filter.isFavorite())),
                param("limit", String.valueOf(filter.limit())),
                param("offset", String.valueOf(filter.offset())));
        if (!query.isEmpty()) {
            path.append('?').append(query);
        }
        return call(OP_DOCUMENTS, "GET", path.toString(), null, null,
                "documents-array.schema.json", DOCUMENTS);
    }

    @Override
    public BankApiResult<DocumentIdResponse> createDocument(long clientId, CreateDocumentRequest request,
                                                            String idempotencyKey) {
        return call(OP_DOCUMENT_CREATE, "POST", "/api/v1/clients/" + clientId + "/documents",
                MAPPER.writeValueAsString(request), idempotencyKey,
                "document-create-response.schema.json", DOCUMENT_ID);
    }

    @Override
    public BankApiResult<DocumentDto> patchDocument(long clientId, long documentId,
                                                    PatchDocumentRequest request) {
        return call(OP_DOCUMENT_PATCH, "PATCH",
                "/api/v1/clients/" + clientId + "/documents/" + documentId,
                MAPPER.writeValueAsString(request), null, "document.schema.json", DOCUMENT);
    }

    @Override
    public BankApiResult<DocumentDto> signDocument(long clientId, long documentId,
                                                   SignDocumentRequest request, String idempotencyKey) {
        return call(OP_DOCUMENT_SIGN, "POST",
                "/api/v1/clients/" + clientId + "/documents/" + documentId + "/sign",
                MAPPER.writeValueAsString(request), idempotencyKey, "document.schema.json", DOCUMENT);
    }

    @Override
    public BankApiResult<UniversalSearchResponse> universalSearch(UniversalSearchRequest request) {
        return call(OP_UNIVERSAL_SEARCH, "POST", "/api/v1/search",
                MAPPER.writeValueAsString(request), null,
                "universal-search-response.schema.json", UNIVERSAL_SEARCH);
    }

    // ==================== общий вызов ====================

    private <T> BankApiResult<T> call(String operation, String method, String path,
                                      String requestBody, String idempotencyKey,
                                      String responseSchema, TypeReference<T> type) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(props.getBaseUrl() + path))
                .timeout(props.getTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (idempotencyKey != null) {
            builder.header("X-Idempotency-Key", idempotencyKey);
        }
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(requestBody));
        }

        int status;
        String body;
        try {
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            status = response.statusCode();
            body = response.body();
        } catch (java.net.http.HttpTimeoutException e) {
            return failure(operation, path, 504, "TIMEOUT",
                    "Банк не ответил за " + props.getTimeout(), true, requestBody);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(operation, path, 502, "INTERRUPTED", "Вызов банка прерван", true, requestBody);
        } catch (Exception e) {
            return failure(operation, path, 502, "UNAVAILABLE",
                    "Банк недоступен: " + e.getMessage(), true, requestBody);
        }

        if (status < 200 || status >= 300) {
            BankApiError error = parseError(status, body);
            record(operation, requestBody, body, "UPSTREAM_ERROR", error.code(), status);
            log.warn("Bank API {} -> {} ({})", operation, status, error.message());
            return new BankApiResult<>(null, error, status);
        }

        try {
            T value = MAPPER.readValue(body, type);
            ContractValidator.validate(contracts.getRoot()
                    .resolve("bank-api/schemas").resolve(responseSchema).toUri(), body);
            record(operation, requestBody, body, "OK", null, status);
            return status == 201 ? BankApiResult.created(value) : BankApiResult.ok(value);
        } catch (Exception e) {
            return failure(operation, path, 502, "INVALID_RESPONSE",
                    "Невалидный ответ банка: " + e.getMessage(), false, requestBody);
        }
    }

    private <T> BankApiResult<T> failure(String operation, String path, int status, String code,
                                         String message, boolean retryable, String requestBody) {
        record(operation, requestBody, "{\"error\":\"" + message + "\"}", "UPSTREAM_ERROR", code, status);
        log.warn("Bank API {} -> {} {}", operation, status, message);
        return new BankApiResult<>(null, new BankApiError(status, code, message, retryable), status);
    }

    private BankApiError parseError(int status, String body) {
        String code = switch (status) {
            case 400 -> "BAD_REQUEST";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            case 422 -> "UNPROCESSABLE";
            default -> status >= 500 ? "INTERNAL_ERROR" : "HTTP_" + status;
        };
        String message = "Банк вернул HTTP " + status;
        try {
            JsonNode node = MAPPER.readTree(body);
            JsonNode error = node.path("error");
            if (error.isObject()) {
                if (!error.path("code").asString("").isBlank()) {
                    code = error.path("code").asString();
                }
                if (!error.path("message").asString("").isBlank()) {
                    message = error.path("message").asString();
                }
            } else {
                if (!node.path("message").asString("").isBlank()) {
                    message = node.path("message").asString();
                }
                if (!node.path("error").asString("").isBlank() && !error.isObject()) {
                    code = node.path("error").asString();
                }
            }
        } catch (Exception ignored) {
            // тело не JSON — оставляем код/сообщение по HTTP-статусу
        }
        return new BankApiError(status, code, message, status >= 500);
    }

    private void record(String operation, String requestBody, String responseBody,
                        String status, String errorCode, int httpStatus) {
        trace.recordApiCall(operation, requestBody, responseBody, status, errorCode, true);
        log.debug("Bank API {} -> {} (HTTP {})", operation, status, httpStatus);
    }

    private static String param(String name, String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return name + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String query(String... parts) {
        StringBuilder query = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isBlank()) {
                continue;
            }
            if (!query.isEmpty()) {
                query.append('&');
            }
            query.append(part);
        }
        return query.toString();
    }
}
