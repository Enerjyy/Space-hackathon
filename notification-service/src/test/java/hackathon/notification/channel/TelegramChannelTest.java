package hackathon.notification.channel;

import hackathon.notification.config.NotificationProperties;
import hackathon.notification.dto.EventType;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelegramChannelTest {

    private MockWebServer server;
    private NotificationProperties properties;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        properties = new NotificationProperties();
        properties.getTelegram().setApiUrl(server.url("/").toString().replaceAll("/$", ""));
        properties.getTelegram().setBotToken("TEST-TOKEN");
        properties.getTelegram().setChatId("100200300");
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private NotificationRequest request(String chatId) {
        return new NotificationRequest(2000000030L, EventType.CUSTOM, chatId, null, Map.of());
    }

    @Test
    void sendPostsToBotSendMessageEndpointWithChatIdAndText() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"ok\":true,\"result\":{\"message_id\":1}}"));

        TelegramChannel channel = new TelegramChannel(properties);
        SendResult result = channel.send("привет из теста", request(null));

        assertTrue(result.success());
        assertEquals("telegram", result.channel());
        assertNull(result.error());

        RecordedRequest recorded = server.takeRequest();
        assertEquals("/botTEST-TOKEN/sendMessage", recorded.getPath());
        String body = recorded.getBody().readUtf8();
        assertTrue(body.contains("\"chat_id\":\"100200300\""), body);
        assertTrue(body.contains("\"text\":\"привет из теста\""), body);
    }

    @Test
    void requestChatIdOverridesConfiguredOne() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"ok\":true}"));

        TelegramChannel channel = new TelegramChannel(properties);
        SendResult result = channel.send("текст", request("999888777"));

        assertTrue(result.success());
        RecordedRequest recorded = server.takeRequest();
        String body = recorded.getBody().readUtf8();
        assertTrue(body.contains("\"chat_id\":\"999888777\""), body);
    }

    @Test
    void telegramApiErrorReturnsFailureResult() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500));

        TelegramChannel channel = new TelegramChannel(properties);
        SendResult result = channel.send("текст", request(null));

        assertFalse(result.success());
        assertEquals("telegram", result.channel());
        assertTrue(result.error() != null && !result.error().isBlank());
    }

    @Test
    void emptyBotTokenReturnsFailureWithoutNetworkCall() throws Exception {
        properties.getTelegram().setBotToken("");
        TelegramChannel channel = new TelegramChannel(properties);

        SendResult result = channel.send("текст", request(null));

        assertFalse(result.success());
        assertEquals("telegram token not configured", result.error());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    void noChatIdAnywhereReturnsFailure() throws Exception {
        properties.getTelegram().setChatId("");
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"ok\":true}"));

        TelegramChannel channel = new TelegramChannel(properties);
        SendResult result = channel.send("текст", request(null));

        assertFalse(result.success());
        assertEquals("chat id not configured", result.error());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    void telegramResponseNotArrivingInTimeHitsTimeoutAndReturnsFailureFast() throws Exception {
        properties.getTelegram().setResponseTimeoutMs(200);
        // Ответа не будет 3 секунды — канал должен отказаться ждать уже через ~200 мс.
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"ok\":true}")
                .setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS));

        TelegramChannel channel = new TelegramChannel(properties);
        long startNanos = System.nanoTime();
        SendResult result = channel.send("текст", request(null));
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;

        assertFalse(result.success(), "ожидалась неудача по таймауту, получено: " + result);
        assertTrue(result.error() != null && !result.error().isBlank());
        assertTrue(elapsedMs < 2500, "отказ должен прийти быстро, а не через " + elapsedMs + " мс");
    }
}
