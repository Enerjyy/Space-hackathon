package hackathon.notification.telegram;

import hackathon.notification.config.NotificationProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Поллер входящих обновлений бота (long polling getUpdates) — работает
 * без публичного URL, прямо с локальной машины.
 *
 * Ловит команду /start <userId> (её Telegram присылает, когда пользователь
 * перешёл по глубокой ссылке https://t.me/<бот>?start=<userId>), связывает
 * userId с chat_id в TelegramLinkService и отвечает пользователю подтверждением.
 */
@Component
public class TelegramUpdatesPoller {

    private static final Logger log = LoggerFactory.getLogger(TelegramUpdatesPoller.class);
    private static final String CONFIRMATION_TEXT =
            "✅ Аккаунт привязан — уведомления будут приходить в этот чат.";
    private static final String HINT_TEXT =
            "Чтобы привязать аккаунт, откройте ссылку из приложения (t.me/...?start=...).";

    private final NotificationProperties properties;
    private final TelegramApiClient api;
    private final TelegramLinkService links;
    /** update_id последнего обработанного апдейта; -1 = ничего не обработано. */
    private final AtomicLong lastUpdateId = new AtomicLong(-1);

    public TelegramUpdatesPoller(NotificationProperties properties,
                                  TelegramApiClient api,
                                  TelegramLinkService links) {
        this.properties = properties;
        this.api = api;
        this.links = links;
    }

    @Scheduled(fixedDelayString = "${notification.telegram.polling-interval-ms:3000}")
    void poll() {
        if (!properties.getTelegram().isPollingEnabled()
                || properties.getTelegram().getBotToken() == null
                || properties.getTelegram().getBotToken().isBlank()) {
            return;
        }
        try {
            long offset = lastUpdateId.get() == -1 ? 0 : lastUpdateId.get() + 1;
            for (TelegramApiClient.TelegramUpdate update : api.getUpdates(offset)) {
                lastUpdateId.set(update.updateId());
                handle(update);
            }
        } catch (RuntimeException e) {
            // Сеть/API могут быть недоступны — поллер не должен валить приложение.
            log.warn("Не удалось получить обновления Telegram: {}", e.getMessage());
        }
    }

    private void handle(TelegramApiClient.TelegramUpdate update) {
        if (update.message() == null || update.message().text() == null) {
            return;
        }
        String text = update.message().text().trim();
        if (!text.startsWith("/start")) {
            return; // обычные сообщения игнорируем
        }
        String chatId = String.valueOf(update.message().chat().id());
        String payload = text.substring("/start".length()).trim();
        if (payload.isEmpty()) {
            sendSafely(chatId, HINT_TEXT);
            return;
        }
        try {
            long userId = Long.parseLong(payload);
            links.link(userId, chatId);
            sendSafely(chatId, CONFIRMATION_TEXT);
        } catch (NumberFormatException e) {
            log.debug("Странный payload в /start: '{}'", payload);
        }
    }

    private void sendSafely(String chatId, String text) {
        try {
            api.sendMessage(chatId, text);
        } catch (RuntimeException e) {
            log.warn("Не удалось отправить ответ в chat_id {}: {}", chatId, e.getMessage());
        }
    }
}
