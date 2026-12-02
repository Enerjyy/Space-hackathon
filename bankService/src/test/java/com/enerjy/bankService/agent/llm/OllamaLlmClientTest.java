package com.enerjy.bankService.agent.llm;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Диагностичность сбоев LLM: {@link OllamaLlmClient} различает причины
 * (модель не скачана / сервис не отвечает / таймаут / некорректный ответ) —
 * чтобы агент в чате объяснял конкретную причину, а не общий сбой.
 */
class OllamaLlmClientTest {

    private HttpServer server;
    private OllamaLlmClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.setExecutor(Executors.newSingleThreadExecutor());
        server.start();
        LlmProperties props = new LlmProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://localhost:" + server.getAddress().getPort());
        props.setModel("qwen2.5:7b-instruct");
        props.setTimeout(java.time.Duration.ofSeconds(5));
        client = new OllamaLlmClient(props);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void respond(int status, String body) {
        server.createContext("/api/chat", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
    }

    @Test
    void modelNotParsedAs404WithOllamaErrorBody() {
        respond(404, "{\"error\":\"model \\\"qwen2.5:7b-instruct\\\" not found, try pulling it first\"}");
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client.completeJson("сис", "юзер"));
        assertEquals(LlmUnavailableException.Reason.MODEL_NOT_FOUND, e.reason());
        assertTrue(e.getMessage().contains("404"));
    }

    @Test
    void serverErrorMappedToServiceUnavailable() {
        respond(500, "{\"error\":\"boom\"}");
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client.completeJson("сис", "юзер"));
        assertEquals(LlmUnavailableException.Reason.SERVICE_UNAVAILABLE, e.reason());
    }

    @Test
    void emptyContentMappedToBadResponse() {
        respond(200, "{\"message\":{\"role\":\"assistant\",\"content\":\"\"}}");
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> client.completeJson("сис", "юзер"));
        assertEquals(LlmUnavailableException.Reason.BAD_RESPONSE, e.reason());
    }

    @Test
    void validResponsePassesThrough() {
        respond(200, "{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"intent\\\":\\\"AMBIGUOUS\\\"}\"}}");
        assertEquals("{\"intent\":\"AMBIGUOUS\"}", client.completeJson("сис", "юзер"));
    }

    @Test
    void connectionRefusedMappedToServiceUnavailable() throws Exception {
        int deadPort = server.getAddress().getPort();
        server.stop(0);
        server = null;
        LlmProperties props = new LlmProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://localhost:" + deadPort);
        props.setModel("qwen2.5:7b-instruct");
        props.setTimeout(java.time.Duration.ofSeconds(2));
        OllamaLlmClient dead = new OllamaLlmClient(props);
        LlmUnavailableException e = assertThrows(LlmUnavailableException.class,
                () -> dead.completeJson("сис", "юзер"));
        assertEquals(LlmUnavailableException.Reason.SERVICE_UNAVAILABLE, e.reason());
    }
}
