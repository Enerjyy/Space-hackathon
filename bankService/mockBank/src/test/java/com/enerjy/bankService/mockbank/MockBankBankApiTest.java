package com.enerjy.bankService.mockbank;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 5C (ADR-12/ADR-14): контракты нового API архива на мок-банке —
 * клиенты/контрагенты/баланс/документы, полный жизненный цикл статусов,
 * идемпотентность, негативные сценарии (404/400/409/422) и режимы сбоев.
 *
 * <p>Данные — сидированный ×10-набор: клиент {@code 2000000100} (2 счёта,
 * контрагенты, документы во всех статусах).</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "mockbank.contracts-path=../../contracts",
                "mockbank.bank-api-path=../../bank-api",
                "payment.confirmation.sweep-interval=PT1H"
        })
class MockBankBankApiTest {

    private static final long CLIENT = 2000000100L;
    private static final String ACCOUNT = "BY02BPSB20261000000000000000";
    private static final String CP_NAME = "ООО Ромашка 1";
    private static final String CP_UNP = "400000001";
    private static final String CP_ACCOUNT = "BY02BPSB20272000000000000000";
    private static final String CP_BIC = "BPSBBY2X";
    /** Исполненный документ клиента — для негативных проверок редактирования. */
    private static final long EXECUTED_DOC = 21000006L;

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static EmbeddedPostgres postgres;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) throws IOException {
        if (postgres == null) {
            postgres = EmbeddedPostgres.builder().start();
        }
        registry.add("spring.datasource.url",
                () -> postgres.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
            postgres = null;
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MockBankProperties properties;

    private RestClient client;

    private record Response(int status, String body, HttpHeaders headers) {
        JsonNode json() {
            try {
                return MAPPER.readTree(body);
            } catch (Exception e) {
                throw new AssertionError("Тело не JSON: " + body, e);
            }
        }
    }

    @BeforeEach
    void setUp() {
        client = RestClient.create("http://localhost:" + port);
        properties.setMode(MockBankProperties.Mode.HAPPY);
        properties.getOperations().clear();
        properties.getLatency().setMinMs(0);
        properties.getLatency().setMaxMs(0);
        client.post().uri("/admin/reset").retrieve().body(Map.class);
    }

    // ==================== позитив: чтение ====================

    @Test
    void clientIsReturnedWithAccountsAndRequisites() {
        Response response = call(HttpMethod.GET, "/api/v1/clients/" + CLIENT, null, null);
        assertEquals(200, response.status());
        JsonNode client = response.json();
        assertEquals(CLIENT, client.path("id").asLong());
        assertTrue(client.path("accounts").size() >= 1, "у клиента есть счета");
        assertFalse(client.path("unp").asString("").isBlank(), "УНП клиента");
        assertFalse(client.path("name").asString("").isBlank(), "имя клиента");
    }

    @Test
    void counterpartiesAreFilteredByUnpAndName() {
        Response byUnp = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/counterparties?unp=" + CP_UNP, null, null);
        assertEquals(200, byUnp.status());
        JsonNode byUnpList = byUnp.json();
        assertTrue(byUnpList.isArray() && !byUnpList.isEmpty(), "найден контрагент по УНП");
        assertEquals(CP_UNP, byUnpList.get(0).path("unp").asString());

        Response byName = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/counterparties?name=Ромашка", null, null);
        assertEquals(200, byName.status());
        assertTrue(byName.json().isArray());
        assertTrue(byName.json().size() >= 1, "поиск по имени нечувствителен к регистру");
    }

    @Test
    void balanceIsReturnedForAccount() {
        Response response = call(HttpMethod.GET, "/api/v1/accounts/" + ACCOUNT + "/balance", null, null);
        assertEquals(200, response.status());
        JsonNode balance = response.json();
        assertEquals(ACCOUNT, balance.path("accountNumber").asString());
        assertEquals("18.00", balance.path("balance").asString());
        assertEquals("BYN", balance.path("currency").path("alphaCode").asString());
    }

    @Test
    void documentsAreFilteredByStatusAndType() {
        Response all = call(HttpMethod.GET, "/api/v1/clients/" + CLIENT + "/documents?limit=100", null, null);
        assertEquals(200, all.status());
        assertTrue(all.json().size() >= 1);

        Response executed = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?statusId=17041&limit=100", null, null);
        assertEquals(200, executed.status());
        for (JsonNode document : executed.json()) {
            assertEquals(17041, document.path("status").path("id").asInt());
        }

        Response drafts = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?docType=PAYDOCBY&statusId=17000&limit=100",
                null, null);
        assertEquals(200, drafts.status());
        for (JsonNode document : drafts.json()) {
            assertEquals("PAYDOCBY", document.path("docType").asString());
            assertEquals(17000, document.path("status").path("id").asInt());
        }
    }

    // ==================== позитив: жизненный цикл ====================

    @Test
    void createPatchSignLifecycleReachesExecuted() {
        long id = createDocument();
        assertTrue(id > 0);

        Response patched = patchDocument(id, fullAttributes(), null);
        assertEquals(200, patched.status());
        assertEquals(17000, patched.json().path("status").path("id").asInt(),
                "после PATCH документ остаётся черновиком");

        Response signed = signDocument(id, UUID.randomUUID().toString());
        assertEquals(200, signed.status());
        JsonNode document = signed.json();
        assertEquals(17041, document.path("status").path("id").asInt(), "sign → Исполнен");
        assertEquals("Исполнен", document.path("status").path("name").asString());
    }

    @Test
    void signTransitionsThroughAcceptedIntoHistory() {
        long id = createDocument();
        patchDocument(id, fullAttributes(), null);
        signDocument(id, UUID.randomUUID().toString());

        // Повторное чтение: статус исполнен, документ виден в списке.
        Response documents = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?statusId=17041&limit=100", null, null);
        List<Long> ids = new ArrayList<>();
        documents.json().forEach(node -> ids.add(node.path("id").asLong()));
        assertTrue(ids.contains(id), "подписанный документ виден как Исполнен");
    }

    // ==================== идемпотентность ====================

    @Test
    void createWithSameIdempotencyKeyReturnsSameDocument() {
        String key = "idem-" + UUID.randomUUID();
        Response first = call(HttpMethod.POST, "/api/v1/clients/" + CLIENT + "/documents",
                createRequest(), key);
        Response second = call(HttpMethod.POST, "/api/v1/clients/" + CLIENT + "/documents",
                createRequest(), key);
        assertEquals(201, first.status());
        assertEquals(201, second.status());
        assertEquals(first.json().path("id").asLong(), second.json().path("id").asLong(),
                "тот же ключ → тот же документ");
        assertNotNull(first.headers().getFirst("Location"), "Location на создание");
    }

    @Test
    void signWithSameIdempotencyKeyReturnsSameExecutedDocument() {
        long id = createDocument();
        patchDocument(id, fullAttributes(), null);
        String key = "sign-" + UUID.randomUUID();
        Response first = signDocument(id, key);
        Response second = signDocument(id, key);
        assertEquals(200, first.status());
        assertEquals(200, second.status());
        assertEquals(first.json().path("id").asLong(), second.json().path("id").asLong());
        assertEquals(17041, second.json().path("status").path("id").asInt());
    }

    @Test
    void idempotencyKeyReusedByAnotherOperationIsConflict() {
        String key = "shared-" + UUID.randomUUID();
        long id = createDocumentWithKey(key);
        patchDocument(id, fullAttributes(), null);
        // Ключ создания использован повторно для подписи → 409 IDEMPOTENCY_CONFLICT.
        Response sign = signDocument(id, key);
        assertEquals(409, sign.status());
        assertEquals("Conflict", sign.json().path("error").asString());
        assertTrue(sign.json().path("message").asString().contains("идемпотентности"));
    }

    // ==================== негатив ====================

    @Test
    void unknownClientAndAccountGive404InArchiveFormats() {
        Response client = call(HttpMethod.GET, "/api/v1/clients/999999999", null, null);
        assertEquals(404, client.status());
        assertEquals(404, client.json().path("status").asInt());
        assertFalse(client.json().path("message").asString().isBlank());

        Response balance = call(HttpMethod.GET,
                "/api/v1/accounts/BY00UNKNOWN0000000000000000/balance", null, null);
        assertEquals(404, balance.status());
        // Балансный формат: error — объект с code/message.
        assertTrue(balance.json().path("error").isObject());
        assertEquals("ACCOUNT_NOT_FOUND", balance.json().path("error").path("code").asString());
    }

    @Test
    void unknownDocumentGives404() {
        Response response = patchDocument(999999999L,
                List.of(new Attribute("PAYMENT_PURPOSE", "x")), null);
        assertEquals(404, response.status());
        assertTrue(response.json().path("message").asString().contains("не найден"));
    }

    @Test
    void createWithoutIdempotencyKeyGives400() {
        Response response = call(HttpMethod.POST, "/api/v1/clients/" + CLIENT + "/documents",
                createRequest(), null);
        assertEquals(400, response.status());
        assertTrue(response.json().path("message").asString().contains("X-Idempotency-Key"));
    }

    @Test
    void createWithInvalidDocTypeGives400() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("docType", "UNKNOWN");
        request.put("serviceType", "MOBILE_CLIENT");
        request.put("customerCreatorId", 30700047);
        Response response = call(HttpMethod.POST, "/api/v1/clients/" + CLIENT + "/documents",
                request, "idem-" + UUID.randomUUID());
        assertEquals(400, response.status());
        assertTrue(response.json().path("message").asString().contains("PAYDOCBY"));
    }

    @Test
    void documentsWithInvalidDateGive400() {
        Response response = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?dateFrom=not-a-date", null, null);
        assertEquals(400, response.status());
        assertTrue(response.json().path("message").asString().contains("dateFrom"));
    }

    @Test
    void patchExecutedDocumentGives409() {
        Response response = patchDocument(EXECUTED_DOC,
                List.of(new Attribute("PAYMENT_PURPOSE", "попытка правки")), null);
        assertEquals(409, response.status());
        assertTrue(response.json().path("message").asString().contains("черновик"));
    }

    @Test
    void signIncompleteDocumentGives422() {
        long id = createDocument();
        Response response = signDocument(id, "sign-" + UUID.randomUUID());
        assertEquals(422, response.status());
        assertTrue(response.json().path("message").asString().contains("обязательные реквизиты"));
    }

    @Test
    void repeatSignOfExecutedDocumentGives409() {
        long id = createDocument();
        patchDocument(id, fullAttributes(), null);
        assertEquals(200, signDocument(id, "sign-a-" + UUID.randomUUID()).status());
        Response again = signDocument(id, "sign-b-" + UUID.randomUUID());
        assertEquals(409, again.status());
        assertTrue(again.json().path("message").asString().contains("исполнен"));
    }

    // ==================== админ: отклонение ====================

    @Test
    void adminRejectsDraftAndSigningRejectedGives409() {
        long id = createDocument();
        patchDocument(id, fullAttributes(), null);

        Response rejected = call(HttpMethod.POST,
                "/admin/bank-api/documents/" + id + "/reject", null, null);
        assertEquals(200, rejected.status());
        assertEquals(17040, rejected.json().path("status").path("id").asInt());
        assertEquals("Отклонен", rejected.json().path("status").path("name").asString());

        Response sign = signDocument(id, "sign-" + UUID.randomUUID());
        assertEquals(409, sign.status());
        assertTrue(sign.json().path("message").asString().contains("отклонён"));
    }

    // ==================== режимы сбоев ====================

    @Test
    void error500ModeFailsDocumentsList() {
        properties.getOperations().put("documents", MockBankProperties.Mode.ERROR500);
        Response response = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?limit=10", null, null);
        assertEquals(500, response.status());
        assertTrue(response.json().path("message").asString().contains("режим сбоя"));
    }

    @Test
    void emptyModeGivesEmptyDocumentAndCounterpartyLists() {
        properties.getOperations().put("documents", MockBankProperties.Mode.EMPTY);
        properties.getOperations().put("counterparties", MockBankProperties.Mode.EMPTY);

        Response documents = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?limit=10", null, null);
        assertEquals(200, documents.status());
        assertTrue(documents.json().isArray() && documents.json().isEmpty());

        Response counterparties = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/counterparties", null, null);
        assertEquals(200, counterparties.status());
        assertTrue(counterparties.json().isArray() && counterparties.json().isEmpty());
    }

    @Test
    void flakyModeFailsFirstThenSucceeds() {
        properties.setFlakyFailures(1);
        properties.getOperations().put("documents", MockBankProperties.Mode.FLAKY);

        Response first = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?limit=10", null, null);
        Response second = call(HttpMethod.GET,
                "/api/v1/clients/" + CLIENT + "/documents?limit=10", null, null);
        assertEquals(500, first.status());
        assertEquals(200, second.status());
    }

    // ==================== helpers ====================

    private Response call(HttpMethod method, String path, Object body, String idempotencyKey) {
        RestClient.RequestBodySpec spec = client.method(method).uri(path);
        if (idempotencyKey != null) {
            spec.header("X-Idempotency-Key", idempotencyKey);
        }
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(MAPPER.writeValueAsString(body));
        }
        return spec.exchange((request, response) -> new Response(
                response.getStatusCode().value(),
                new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8),
                response.getHeaders()));
    }

    private Map<String, Object> createRequest() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("docType", "PAYDOCBY");
        request.put("serviceType", "MOBILE_CLIENT");
        request.put("customerCreatorId", 30700047);
        return request;
    }

    private long createDocument() {
        return createDocumentWithKey("create-" + UUID.randomUUID());
    }

    private long createDocumentWithKey(String key) {
        Response response = call(HttpMethod.POST, "/api/v1/clients/" + CLIENT + "/documents",
                createRequest(), key);
        assertEquals(201, response.status(), "создание черновика: " + response.body());
        return response.json().path("id").asLong();
    }

    private Response patchDocument(long id, List<Attribute> attributes, Boolean favorite) {
        Map<String, Object> request = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Attribute attribute : attributes) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("enumName", attribute.name());
            item.put("value", attribute.value());
            list.add(item);
        }
        request.put("attributes", list);
        if (favorite != null) {
            request.put("isFavorite", favorite);
        }
        return call(HttpMethod.PATCH,
                "/api/v1/clients/" + CLIENT + "/documents/" + id, request, null);
    }

    private Response signDocument(long id, String key) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("signerId", 30700047);
        request.put("signType", "GOS_ECP");
        request.put("signature", "ZGVtby1zaWduYXR1cmU=");
        return call(HttpMethod.POST,
                "/api/v1/clients/" + CLIENT + "/documents/" + id + "/sign", request, key);
    }

    private record Attribute(String name, String value) {
    }

    private List<Attribute> fullAttributes() {
        List<Attribute> attributes = new ArrayList<>();
        attributes.add(new Attribute("PAYMENT_TYPE", "1"));
        attributes.add(new Attribute("PAYMENT_URGENCY", "21"));
        attributes.add(new Attribute("CHARGES_TYPE", "1"));
        attributes.add(new Attribute("PAYMENT_PURPOSE", "Оплата по договору"));
        attributes.add(new Attribute("COMMON_COLUMNS_DOC_DATE", "01.12.2026"));
        attributes.add(new Attribute("COMMON_COLUMNS_DOC_NUMBER", "AI-" + UUID.randomUUID()
                .toString().substring(0, 8).toUpperCase()));
        attributes.add(new Attribute("COMMON_COLUMNS_CUSTOMER_UNP", "300000001"));
        attributes.add(new Attribute("COMMON_COLUMNS_CUSTOMER_ACCOUNT", ACCOUNT));
        attributes.add(new Attribute("COMMON_COLUMNS_CUSTOMER_CURRENCY_CODE", "933"));
        attributes.add(new Attribute("COMMON_COLUMNS_AMOUNT", "1234.56"));
        attributes.add(new Attribute("COMMON_COLUMNS_CONTRAGENT", CP_NAME));
        attributes.add(new Attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER", CP_UNP));
        attributes.add(new Attribute("COMMON_COLUMNS_CONTRAGENT_ACCOUNT", CP_ACCOUNT));
        attributes.add(new Attribute("CONTRAGENT_BANK_NAME", "ОАО 'СБЕР БАНК' Г.МИНСК"));
        attributes.add(new Attribute("COMMON_COLUMNS_CONTRAGENT_BANK_BIC", CP_BIC));
        attributes.add(new Attribute("COMMON_COLUMNS_CONTRAGENT_BANK_COUNTRY_CODE", "112"));
        return attributes;
    }
}
