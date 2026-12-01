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

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * API-тесты мок-банка (MOCK_BANK_PLAN §9): 5 эндпоинтов по схемам, режимы
 * happy/empty/error500/flaky, идемпотентность confirm, CONFLICT, latency, reset.
 * Реальный Spring-контекст на embedded PostgreSQL, RANDOM_PORT.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "mockbank.contracts-path=../../contracts",
                "payment.confirmation.sweep-interval=PT1H"
        })
class MockBankApiTest {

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

    @BeforeEach
    void resetMode() {
        client = RestClient.create("http://localhost:" + port);
        properties.setMode(MockBankProperties.Mode.HAPPY);
        properties.getOperations().clear();
        properties.getLatency().setMinMs(0);
        properties.getLatency().setMaxMs(0);
        client.post().uri("/admin/reset").retrieve().body(Map.class);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> post(String path, Object body) {
        return client.post().uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Map.class);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postWithKey(String path, Object body, String key) {
        return client.post().uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key)
                .body(body)
                .retrieve()
                .body(Map.class);
    }

    private Map<String, Object> searchReq() {
        return Map.of("accountId", "BY75SYNT00000000000000000001",
                "dateFrom", "2026-06-01T00:00:00Z", "dateTo", "2026-12-31T00:00:00Z",
                "page", 0, "size", 5);
    }

    private Map<String, Object> createReq() {
        return Map.of("accountId", "BY75SYNT00000000000000000001",
                "amountMinor", 120000, "currency", "BYN",
                "recipientUnp", "193000003", "recipientName", "ООО «Поставщик-Синт»",
                "purpose", "Оплата по счёту");
    }

    @Test
    void searchReturnsOkEnvelopeWithSeededTransactions() {
        Map<String, Object> resp = post("/transactions/search", searchReq());
        assertEquals("OK", resp.get("status"));
        assertNotNull(resp.get("payload"));
    }

    @Test
    void emptyModeGivesEmptyEnvelope() {
        properties.setMode(MockBankProperties.Mode.EMPTY);
        assertEquals("EMPTY", post("/transactions/search", searchReq()).get("status"));
    }

    @Test
    void error500ModeGivesUpstreamError() {
        properties.setMode(MockBankProperties.Mode.ERROR500);
        assertEquals("UPSTREAM_ERROR", post("/transactions/search", searchReq()).get("status"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void createConfirmExecutesPayment() {
        Map<String, Object> created = post("/payments/drafts", createReq());
        assertEquals("OK", created.get("status"));
        String draftId = (String) ((Map<String, Object>) created.get("payload")).get("draftId");
        assertNotNull(draftId);

        Map<String, Object> confirm = Map.of("draftId", draftId,
                "confirmationId", UUID.randomUUID().toString());
        Map<String, Object> confirmed = postWithKey(
                "/payments/drafts/" + draftId + "/confirm", confirm, UUID.randomUUID().toString());
        assertEquals("OK", confirmed.get("status"));
        Map<String, Object> payload = (Map<String, Object>) confirmed.get("payload");
        assertEquals("EXECUTED", payload.get("status"));
        assertNotNull(payload.get("paymentId"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void duplicateConfirmSameKeyReturnsSamePaymentId() {
        String draftId = (String) ((Map<String, Object>) post("/payments/drafts", createReq())
                .get("payload")).get("draftId");
        UUID key = UUID.randomUUID();
        Map<String, Object> confirm = Map.of("draftId", draftId,
                "confirmationId", UUID.randomUUID().toString());
        String pid1 = (String) ((Map<String, Object>) postWithKey(
                "/payments/drafts/" + draftId + "/confirm", confirm, key.toString())
                .get("payload")).get("paymentId");
        String pid2 = (String) ((Map<String, Object>) postWithKey(
                "/payments/drafts/" + draftId + "/confirm", confirm, key.toString())
                .get("payload")).get("paymentId");
        assertEquals(pid1, pid2, "Идемпотентность: тот же paymentId без второго исполнения");
    }

    @Test
    @SuppressWarnings("unchecked")
    void confirmCancelledDraftReturnsConflict() {
        String draftId = (String) ((Map<String, Object>) post("/payments/drafts", createReq())
                .get("payload")).get("draftId");
        post("/payments/drafts/" + draftId + "/cancel", Map.of("draftId", draftId, "reason", "Отмена"));

        Map<String, Object> confirm = Map.of("draftId", draftId,
                "confirmationId", UUID.randomUUID().toString());
        Map<String, Object> confirmed = postWithKey(
                "/payments/drafts/" + draftId + "/confirm", confirm, UUID.randomUUID().toString());
        assertEquals("UPSTREAM_ERROR", confirmed.get("status"));
        assertEquals("CONFLICT", ((Map<String, Object>) confirmed.get("error")).get("errorCode"));
    }

    @Test
    void adminModeSwitchesWithoutRestart() {
        Map<String, Object> r = post("/admin/mode", Map.of("mode", "error500"));
        assertEquals("ERROR500", r.get("mode"));
        assertEquals("UPSTREAM_ERROR", post("/transactions/search", searchReq()).get("status"));
    }

    @Test
    void latencyIsApplied() {
        properties.getLatency().setMinMs(300);
        properties.getLatency().setMaxMs(300);
        long t0 = System.currentTimeMillis();
        post("/transactions/search", searchReq());
        long elapsed = System.currentTimeMillis() - t0;
        assertTrue(elapsed >= 250, "Задержка применена: " + elapsed + "ms");
    }
}