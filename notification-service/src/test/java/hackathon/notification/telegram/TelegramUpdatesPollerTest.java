package hackathon.notification.telegram;

import hackathon.notification.config.NotificationProperties;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelegramUpdatesPollerTest {

    private MockWebServer server;
    private NotificationProperties properties;
    private TelegramLinkService links;
    private TelegramUpdatesPoller poller;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        properties = new NotificationProperties();
        properties.getTelegram().setApiUrl(server.url("/").toString().replaceAll("/$", ""));
        properties.getTelegram().setBotToken("TEST-TOKEN");
        links = new TelegramLinkService();
        poller = new TelegramUpdatesPoller(properties, new TelegramApiClient(properties), links);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private void enqueueUpdate(long updateId, long chatId, String text) {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                "{\"ok\":true,\"result\":[{\"update_id\":%d,\"message\":{\"chat\":{\"id\":%d},\"text\":\"%s\"}}]}"
                        .formatted(updateId, chatId, text)));
    }

    private void enqueueEmptyUpdates() {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"ok\":true,\"result\":[]}"));
    }

    private void enqueueSendMessageOk() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"ok\":true}"));
    }

    @Test
    void pollProcessesStartCommandLinksUserAndSendsConfirmation() throws Exception {
        enqueueUpdate(100, 100200300, "/start 2000000030");
        enqueueSendMessageOk();

        poller.poll();

        assertEquals(Optional.of("100200300"), links.resolveChatId(2000000030L));

        RecordedRequest getUpdates = takeRequestOrFail();
        assertTrue(getUpdates.getPath().startsWith("/botTEST-TOKEN/getUpdates"), getUpdates.getPath());

        RecordedRequest confirmation = takeRequestOrFail();
        assertEquals("/botTEST-TOKEN/sendMessage", confirmation.getPath());
        String body = confirmation.getBody().readUtf8();
        assertTrue(body.contains("\"chat_id\":\"100200300\""), body);
        assertTrue(body.contains("привязан"), body);
    }

    @Test
    void pollAdvancesOffsetAfterProcessingUpdate() throws Exception {
        enqueueUpdate(100, 100200300, "/start 2000000030");
        enqueueSendMessageOk();
        enqueueEmptyUpdates();

        poller.poll();
        poller.poll();

        server.takeRequest(); // первый getUpdates
        server.takeRequest(); // подтверждение
        RecordedRequest second = takeRequestOrFail();
        assertTrue(second.getPath().contains("offset=101"), second.getPath());
    }

    @Test
    void pollIgnoresPlainMessagesAndHintsOnStartWithoutPayload() throws Exception {
        // Один ответ getUpdates с двумя апдейтами: обычное сообщение и /start без payload.
        server.enqueue(new MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                "{\"ok\":true,\"result\":["
                        + "{\"update_id\":200,\"message\":{\"chat\":{\"id\":111},\"text\":\"просто сообщение, не команда\"}},"
                        + "{\"update_id\":201,\"message\":{\"chat\":{\"id\":222},\"text\":\"/start\"}}"
                        + "]}"));
        enqueueSendMessageOk();

        poller.poll();

        // Обычное сообщение и пустой /start не создают привязок...
        assertEquals(Optional.empty(), links.resolveChatId(2000000030L));
        assertTrue(links.size() == 0, "не должно быть привязок");

        // ...но на /start без payload бот отвечает подсказкой.
        RecordedRequest first = takeRequestOrFail();
        assertTrue(first.getPath().startsWith("/botTEST-TOKEN/getUpdates"));
        RecordedRequest hint = takeRequestOrFail();
        assertEquals("/botTEST-TOKEN/sendMessage", hint.getPath());
        String body = hint.getBody().readUtf8();
        assertTrue(body.contains("\"chat_id\":\"222\""), body);
        assertTrue(body.contains("ссылку из приложения"), body);
    }

    /** takeRequest с таймаутом: если poller не сделал запрос, тест упадёт через 10с, а не зависнет. */
    private RecordedRequest takeRequestOrFail() throws InterruptedException {
        RecordedRequest request = server.takeRequest(10, TimeUnit.SECONDS);
        assertNotNull(request, "ожидался HTTP-запрос от poller, но его не было");
        return request;
    }

    @Test
    void pollSkipsWhenNoTokenOrPollingDisabled() throws Exception {
        properties.getTelegram().setPollingEnabled(false);
        poller.poll();
        assertEquals(0, server.getRequestCount());

        properties.getTelegram().setPollingEnabled(true);
        properties.getTelegram().setBotToken("");
        poller.poll();
        assertEquals(0, server.getRequestCount());
    }
}
