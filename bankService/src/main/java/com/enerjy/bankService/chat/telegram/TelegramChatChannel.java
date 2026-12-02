package com.enerjy.bankService.chat.telegram;

import com.enerjy.bankService.chat.ChatChannel;
import com.enerjy.bankService.chat.MessageListener;
import com.enerjy.bankService.chat.model.ChatMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Реализация {@link ChatChannel} поверх Telegram Bot API.
 * Приём — long polling (getUpdates), отправка — sendMessage.
 * Вся телеграмная специфика изолирована здесь: будущий движок чата
 * будет ещё одной реализацией ChatChannel.
 */
@Slf4j
@Component
public class TelegramChatChannel implements ChatChannel {

    private static final String API_BASE = "https://api.telegram.org/bot";

    private final TelegramProperties properties;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    private volatile boolean running = false;
    private volatile long offset = 0;
    private Thread pollingThread;

    public TelegramChatChannel(TelegramProperties properties) {
        this.properties = properties;
    }

    @Override
    public String name() {
        return "telegram";
    }

    @Override
    public void start(MessageListener listener) {
        if (!properties.isEnabled() || properties.getToken().isBlank()) {
            log.warn("Telegram-канал отключён: задайте TELEGRAM_BOT_TOKEN (и telegram.bot.enabled=true)");
            return;
        }
        if (running) {
            return;
        }
        running = true;
        pollingThread = Thread.ofPlatform()
                .name("telegram-polling")
                .daemon(true)
                .start(() -> pollingLoop(listener));
        log.info("Telegram-канал запущен (long polling)");
    }

    @Override
    public void stop() {
        running = false;
        if (pollingThread != null) {
            pollingThread.interrupt();
        }
        log.info("Telegram-канал остановлен");
    }

    private void pollingLoop(MessageListener listener) {
        while (running) {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(API_BASE + properties.getToken()
                                + "/getUpdates?timeout=25&offset=" + offset))
                        .GET()
                        .build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                GetUpdatesResponse body = mapper.readValue(response.body(), GetUpdatesResponse.class);

                for (Update update : body.result()) {
                    offset = update.updateId() + 1;
                    if (update.message() == null || update.message().text() == null) {
                        continue; // игнорируем фото, стикеры и т.п.
                    }
                    listener.onMessage(toChatMessage(update.message()), this);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.warn("Ошибка опроса Telegram: {}", e.getMessage());
                sleepQuietly(3000);
            }
        }
    }

    private ChatMessage toChatMessage(TelegramMessage tgMessage) {
        return new ChatMessage(
                tgMessage.chat() != null && tgMessage.chat().id() != null
                        ? String.valueOf(tgMessage.chat().id()) : null,
                tgMessage.from() != null ? String.valueOf(tgMessage.from().id()) : null,
                tgMessage.from() != null ? tgMessage.from().firstName() : null,
                tgMessage.text(),
                Instant.now()
        );
    }

    @Override
    public void send(String chatId, String text) {
        send(chatId, text, null);
    }

    /**
     * Отправка с reply-клавиатурой (ADR-17): label кнопки = её текст, нажатие
     * отправляет этот текст боту (детерминированный выбор из кнопок поиска).
     */
    @Override
    public void send(String chatId, String text, java.util.List<String> replyLabels) {
        if (properties.getToken().isBlank()) {
            log.error("Нельзя отправить сообщение: токен Telegram-бота не задан");
            return;
        }
        try {
            java.util.Map<String, Object> payload = new java.util.HashMap<>();
            payload.put("chat_id", chatId);
            payload.put("text", text);
            if (replyLabels != null && !replyLabels.isEmpty()) {
                // одна строка кнопок {text: label}; одноразовая — после выбора исчезает
                java.util.List<java.util.Map<String, String>> row = replyLabels.stream()
                        .map(label -> java.util.Map.of("text", label))
                        .toList();
                payload.put("reply_markup", java.util.Map.of(
                        "keyboard", java.util.List.of(row),
                        "one_time_keyboard", true,
                        "resize_keyboard", true));
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(API_BASE + properties.getToken() + "/sendMessage"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            mapper.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (!response.body().contains("\"ok\":true")) {
                log.warn("Telegram sendMessage вернул ошибку: {}", response.body());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("Не удалось отправить сообщение в Telegram: {}", e.getMessage());
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    // ---- DTO для Jackson (snake_case как в Telegram API) ----

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record GetUpdatesResponse(boolean ok, List<Update> result) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Update(long updateId, TelegramMessage message) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record TelegramMessage(TelegramUser from, TelegramChat chat, String text) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record TelegramChat(Long id, String firstName, String username) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record TelegramUser(Long id, String firstName, String username) {
    }
}
