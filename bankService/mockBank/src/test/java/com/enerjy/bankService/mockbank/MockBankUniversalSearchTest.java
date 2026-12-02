package com.enerjy.bankService.mockbank;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 2 нечёткого поиска (ADR-17): {@code POST /api/v1/search} — ILIKE '%…%'
 * по колонкам таблиц и значениям JSONB attributes документов. Проверяются
 * частичное слово, регистр, много/0 совпадений, пустой q → 400 в формате
 * архива, фильтр entityTypes и режимы сбоев (empty/error500/flaky).
 *
 * <p>Данные — сидированный ×10-набор: клиент {@code 2000000100} (ООО Вектор
 * торг 1), контрагент «ООО Ромашка 1», документ 21000007 (№24000007,
 * DOC_REFERENCE IFT00021000007).</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "mockbank.contracts-path=../../contracts",
                "mockbank.bank-api-path=../../bank-api",
                "payment.confirmation.sweep-interval=PT1H"
        })
class MockBankUniversalSearchTest {

    private static final long CLIENT = 2000000100L;
    private static final String CLIENT_NAME = "ООО Вектор торг 1";
    private static final String CLIENT_UNP = "300000001";
    private static final String CP_NAME = "ООО Ромашка 1";
    private static final String CP_UNP = "400000001";
    private static final String ACCOUNT = "BY02BPSB30121000000000000000";
    private static final long DOC = 21000007L;
    private static final String DOC_NUMBER = "24000007";
    private static final String DOC_REFERENCE = "IFT00021000007";
    /** «за оборудование» встречается в назначениях множества документов ×10-набора. */
    private static final String PURPOSE_FRAGMENT = "оборудование";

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

    private record Response(int status, String body) {
        JsonNode json() {
            return MAPPER.readTree(body);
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

    // ==================== позитив: частичное слово и регистр ====================

    @Test
    void partialWordAndLowercaseFindCounterparty() {
        Response response = search("ромашк", null, null);
        assertEquals(200, response.status());
        List<JsonNode> counterparties = matchesOfTypes(response.json(), "COUNTERPARTY");
        assertFalse(counterparties.isEmpty(), "частичное слово в нижнем регистре находит контрагента");
        assertTrue(counterparties.stream().anyMatch(m ->
                        CP_NAME.equals(m.path("title").asString())
                                && CP_UNP.equals(m.path("fields").path("unp").asString())),
                "найден «ООО Ромашка 1» с УНП в fields");
    }

    @Test
    void uppercaseQueryFindsTheSameEntities() {
        Response lower = search("ромашк", List.of("COUNTERPARTY"), null);
        Response upper = search("РОМАШК", List.of("COUNTERPARTY"), null);
        assertEquals(200, lower.status());
        assertEquals(200, upper.status());
        assertEquals(lower.json().path("matches").size(),
                upper.json().path("matches").size(),
                "ILIKE (с fold) нечувствителен к регистру");
    }

    @Test
    void partialClientNameAndUnpFindClient() {
        Response byName = search("вектор торг", List.of("CLIENT"), null);
        assertEquals(200, byName.status());
        assertTrue(matchesOfTypes(byName.json(), "CLIENT").stream().anyMatch(m ->
                String.valueOf(CLIENT).equals(m.path("id").asString())
                        && CLIENT_NAME.equals(m.path("title").asString())), "клиент по имени");

        Response byUnp = search(CLIENT_UNP, List.of("CLIENT"), null);
        assertEquals(200, byUnp.status());
        assertTrue(matchesOfTypes(byUnp.json(), "CLIENT").stream().anyMatch(m ->
                String.valueOf(CLIENT).equals(m.path("id").asString())), "клиент по УНП");
    }

    // ==================== позитив: документы по атрибутам JSONB ====================

    @Test
    void documentFoundByDocNumberAndReference() {
        for (String query : List.of(DOC_NUMBER, DOC_NUMBER.substring(0, 6),
                DOC_REFERENCE, DOC_REFERENCE.substring(3))) {
            Response response = search(query, List.of("DOCUMENT"), null);
            assertEquals(200, response.status());
            assertTrue(matchesOfTypes(response.json(), "DOCUMENT").stream().anyMatch(m ->
                            String.valueOf(DOC).equals(m.path("id").asString())),
                    "документ " + DOC + " найден по «" + query + "»");
        }
    }

    @Test
    void documentFoundByPurposeCounterpartyAndCounterpartyAccount() {
        // частичное слово из назначения платежа
        assertTrue(findDocument(DOC, "за оборудование"), "назначение платежа");
        // контрагент из атрибутов документа
        assertTrue(findDocument(DOC, CP_NAME), "контрагент");
        // УНП контрагента
        assertTrue(findDocument(DOC, CP_UNP), "УНП контрагента");
        // счёт контрагента
        assertTrue(findDocument(DOC, "301230000000000000"), "счёт контрагента");
        // банк контрагента
        assertTrue(findDocument(DOC, "СБЕР БАНК"), "банк контрагента");
    }

    @Test
    void accountsFoundByPartialNumber() {
        Response response = search("012100000000000000", List.of("ACCOUNT"), null);
        assertEquals(200, response.status());
        List<JsonNode> accounts = matchesOfTypes(response.json(), "ACCOUNT");
        assertTrue(accounts.stream().anyMatch(m -> ACCOUNT.equals(m.path("id").asString())),
                "счёт клиента найден по части номера");
        assertTrue(accounts.stream().allMatch(m ->
                        !m.path("fields").path("clientId").asString().isBlank()),
                "у счёта указан clientId");
    }

    // ==================== много совпадений, лимит, 0 совпадений ====================

    @Test
    void manyMatchesRespectLimit() {
        Response unbounded = search(PURPOSE_FRAGMENT, List.of("DOCUMENT"), null);
        assertEquals(200, unbounded.status());
        assertTrue(unbounded.json().path("matches").size() >= 2,
                "назначение «за оборудование» у многих документов");

        Response limited = search(PURPOSE_FRAGMENT, List.of("DOCUMENT"), 3);
        assertEquals(200, limited.status());
        assertTrue(limited.json().path("matches").size() <= 3, "лимит выдачи соблюдён");
    }

    @Test
    void noMatchesGivesEmptyList() {
        Response response = search("зззнесуществующееслово", null, null);
        assertEquals(200, response.status());
        assertTrue(response.json().path("matches").isArray()
                        && response.json().path("matches").isEmpty(),
                "ноль совпадений → пустой matches");
    }

    @Test
    void entityTypeFilterNarrowsResults() {
        Response onlyCounterparties = search(CP_NAME, List.of("COUNTERPARTY"), null);
        assertEquals(200, onlyCounterparties.status());
        for (JsonNode match : onlyCounterparties.json().path("matches")) {
            assertEquals("COUNTERPARTY", match.path("entityType").asString());
        }

        Response onlyDocuments = search(CP_NAME, List.of("DOCUMENT"), null);
        assertEquals(200, onlyDocuments.status());
        assertTrue(onlyDocuments.json().path("matches").size() >= 1,
                "документы с контрагентом «ООО Ромашка 1» тоже находятся");
        for (JsonNode match : onlyDocuments.json().path("matches")) {
            assertEquals("DOCUMENT", match.path("entityType").asString());
        }
    }

    // ==================== пустой q → 400 в формате архива ====================

    @Test
    void blankQueryGives400InArchiveFormat() {
        for (String q : List.of("", "   ")) {
            Response response = search(q, null, null);
            assertEquals(400, response.status(), "пустой q=" + q + " → 400");
            assertEquals(400, response.json().path("status").asInt(), "формат архива: status");
            assertTrue(response.json().path("message").asString().contains("q обязателен"));
        }
    }

    @Test
    void missingQueryGives400() {
        Response response = post("/api/v1/search", "{}");
        assertEquals(400, response.status());
        assertTrue(response.json().path("message").asString().contains("q"));
    }

    @Test
    void malformedJsonBodyGives400() {
        Response response = post("/api/v1/search", "{not-json");
        assertEquals(400, response.status(), "некорректное тело → 400 (формат архива)");
        assertEquals("Bad Request", response.json().path("error").asString());
    }

    // ==================== режимы сбоев ====================

    @Test
    void emptyModeGivesEmptyMatches() {
        properties.getOperations().put("universal-search", MockBankProperties.Mode.EMPTY);
        Response response = search(PURPOSE_FRAGMENT, null, null);
        assertEquals(200, response.status());
        assertTrue(response.json().path("matches").isEmpty(), "EMPTY → пустой список");
    }

    @Test
    void error500ModeFailsSearch() {
        properties.getOperations().put("universal-search", MockBankProperties.Mode.ERROR500);
        Response response = search(PURPOSE_FRAGMENT, null, null);
        assertEquals(500, response.status());
        assertTrue(response.json().path("message").asString().contains("режим сбоя"));
    }

    @Test
    void flakyModeFailsFirstThenSucceeds() {
        properties.setFlakyFailures(1);
        properties.getOperations().put("universal-search", MockBankProperties.Mode.FLAKY);
        Response first = search(PURPOSE_FRAGMENT, null, null);
        Response second = search(PURPOSE_FRAGMENT, null, null);
        assertEquals(500, first.status());
        assertEquals(200, second.status());
    }

    // ==================== helpers ====================

    private Response search(String q, List<String> entityTypes, Integer limit) {
        StringBuilder body = new StringBuilder();
        body.append("{\"q\":\"").append(q).append('"');
        if (entityTypes != null) {
            body.append(",\"entityTypes\":[");
            for (int i = 0; i < entityTypes.size(); i++) {
                if (i > 0) {
                    body.append(',');
                }
                body.append('"').append(entityTypes.get(i)).append('"');
            }
            body.append(']');
        }
        if (limit != null) {
            body.append(",\"limit\":").append(limit);
        }
        body.append('}');
        return post("/api/v1/search", body.toString());
    }

    private Response post(String path, String rawBody) {
        return client.post().uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(rawBody)
                .exchange((request, response) -> new Response(
                        response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
    }

    private static List<JsonNode> matchesOfTypes(JsonNode response, String... types) {
        List<JsonNode> result = new java.util.ArrayList<>();
        for (JsonNode match : response.path("matches")) {
            for (String type : types) {
                if (type.equals(match.path("entityType").asString())) {
                    result.add(match);
                }
            }
        }
        return result;
    }

    private boolean findDocument(long id, String query) {
        Response response = search(query, List.of("DOCUMENT"), 50);
        return matchesOfTypes(response.json(), "DOCUMENT").stream()
                .anyMatch(m -> String.valueOf(id).equals(m.path("id").asString()));
    }
}
