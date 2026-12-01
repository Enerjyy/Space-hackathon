package com.enerjy.bankService.bank.http;

import com.enerjy.bankService.bank.ConfirmPaymentRequest;
import com.enerjy.bankService.bank.ConfirmPaymentResponse;
import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.CreateDraftRequest;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.PaymentDraftDto;
import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import com.enerjy.bankService.testsupport.RecordingTraceSink;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HttpClientBankAdapter (MOCK_BANK_PLAN §9): HTTP, конверты OK/ERROR, валидация по схеме,
 * сетевой сбой → UPSTREAM_ERROR (не исключение). Лёгкий JDK HttpServer отдаёт schema-валидные
 * fixtures из contracts/ — без БД и кросс-модульных зависимостей.
 */
class HttpClientBankAdapterTest {

    private static final Path CONTRACTS = Path.of("..", "contracts").toAbsolutePath().normalize();

    private HttpServer server;
    private HttpClientBankAdapter adapter;
    private RecordingTraceSink trace;
    private volatile String searchFixture = "transactions/search/response.ok.json";

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/transactions/search", exchange ->
                respond(exchange, searchFixture));
        server.createContext("/payments/drafts", exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/confirm")) {
                respond(exchange, "payments/draft.confirm/response.ok.json");
            } else if (exchange.getRequestURI().getPath().endsWith("/cancel")) {
                respond(exchange, "payments/draft.cancel/response.ok.json");
            } else {
                respond(exchange, "payments/draft.create/response.ok.json");
            }
        });
        server.createContext("/forecast", exchange -> respond(exchange, "forecast/get/response.ok.json"));
        server.createContext("/error", exchange -> respond(exchange, "transactions/search/response.error.json"));
        server.start();

        MockBankProperties props = new MockBankProperties();
        props.setBaseUrl("http://localhost:" + server.getAddress().getPort());
        props.setTimeout(Duration.ofSeconds(5));
        Contracts contracts = new Contracts(CONTRACTS.toString());
        trace = new RecordingTraceSink();
        adapter = new HttpClientBankAdapter(props, contracts, trace);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, String fixture) throws IOException {
        byte[] body = Files.readString(CONTRACTS.resolve(fixture)).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @Test
    void searchReturnsOkEnvelopeOverHttp() {
        SearchTransactionsRequest req = new SearchTransactionsRequest(
                "BY75SYNT00000000000000000001",
                Instant.parse("2026-06-01T00:00:00Z"),
                Instant.parse("2026-12-31T00:00:00Z"),
                null, null, null, 0, 5);
        Envelope<SearchTransactionsResponse> env = adapter.searchTransactions(req);
        assertEquals(Envelope.Status.OK, env.status());
        assertNotNull(env.payload());
        assertEquals(1, trace.calls.size());
        assertTrue(trace.calls.get(0).isMock(), "HTTP-вызов логируется как is_mock=true");
    }

    @Test
    void createDraftReturnsOkEnvelopeOverHttp() {
        CreateDraftRequest create = new CreateDraftRequest(
                "BY75SYNT00000000000000000001", 120000, "BYN",
                "193000003", "ООО «Поставщик-Синт»", "Оплата");
        Envelope<PaymentDraftDto> env = adapter.createDraft(create);
        assertEquals(Envelope.Status.OK, env.status());
        assertNotNull(env.payload().draftId());
    }

    @Test
    void confirmReturnsOkEnvelopeOverHttp() {
        ConfirmPaymentRequest confirm = new ConfirmPaymentRequest(
                UUID.randomUUID().toString(), UUID.randomUUID());
        Envelope<ConfirmPaymentResponse> env = adapter.confirmPayment(confirm);
        assertEquals(Envelope.Status.OK, env.status());
        assertEquals(ConfirmPaymentResponse.PaymentStatus.EXECUTED, env.payload().status());
    }

    @Test
    void errorEnvelopeIsParsedAsUpstreamError() {
        searchFixture = "transactions/search/response.error.json";
        SearchTransactionsRequest req = new SearchTransactionsRequest(
                "BY75SYNT00000000000000000001", null, null, null, null, null, 0, 5);
        Envelope<SearchTransactionsResponse> env = adapter.searchTransactions(req);
        assertEquals(Envelope.Status.UPSTREAM_ERROR, env.status());
        assertNotNull(env.error());
        assertEquals(1, trace.calls.size());
    }

    @Test
    void networkFailureBecomesUpstreamErrorNotException() {
        MockBankProperties props = new MockBankProperties();
        props.setBaseUrl("http://localhost:1"); // заведомо недоступно
        props.setTimeout(Duration.ofMillis(300));
        Contracts contracts = new Contracts(CONTRACTS.toString());
        HttpClientBankAdapter bad = new HttpClientBankAdapter(props, contracts, new RecordingTraceSink());

        SearchTransactionsRequest req = new SearchTransactionsRequest(
                "BY75SYNT00000000000000000001", null, null, null, null, null, 0, 5);
        Envelope<SearchTransactionsResponse> env = bad.searchTransactions(req);
        assertEquals(Envelope.Status.UPSTREAM_ERROR, env.status(),
                "Сетевой сбой → конверт UPSTREAM_ERROR, а не исключение");
        assertNotNull(env.error());
    }
}