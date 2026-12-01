package hackathon.notification.channel;

import hackathon.notification.config.NotificationProperties;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;
import hackathon.notification.telegram.TelegramApiClient;
import hackathon.notification.telegram.TelegramLinkService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Реальная отправка сообщений через Telegram Bot API.
 *
 * chat_id получателя определяется по цепочке:
 * 1. recipientChatId из запроса (если задан);
 * 2. реестр онбординга по clientId (пользователь переходил по глубокой ссылке t.me/...?start=...);
 * 3. chat-id по умолчанию из конфига.
 *
 * Токен задаётся в application.yml (notification.telegram.*).
 * Никогда не пробрасывает исключения: неудача = SendResult(false, причина).
 */
@Component
public class TelegramChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(TelegramChannel.class);

    private final NotificationProperties properties;
    private final TelegramLinkService linkService;
    private final TelegramApiClient api;

    public TelegramChannel(NotificationProperties properties,
                          TelegramLinkService linkService,
                          TelegramApiClient api) {
        this.properties = properties;
        this.linkService = linkService;
        this.api = api;
    }

    @Override
    public String name() {
        return "telegram";
    }

    @Override
    public boolean isEnabled() {
        return properties.getTelegram().isEnabled();
    }

    @Override
    public SendResult send(String text, NotificationRequest request) {
        String botToken = properties.getTelegram().getBotToken();
        if (botToken == null || botToken.isBlank()) {
            return new SendResult(name(), false, "telegram token not configured");
        }
        String chatId = resolveChatId(request);
        if (chatId == null || chatId.isBlank()) {
            return new SendResult(name(), false, "chat id not configured");
        }
        try {
            api.sendMessage(chatId, text);
            log.info("[TELEGRAM] отправлено в chat_id {}: {}", chatId, text);
            return new SendResult(name(), true, null);
        } catch (RuntimeException e) {
            // Ловим именно RuntimeException, а не только RestClientException:
            // при таймауте JDK-клиент может выбросить и CancellationException —
            // контракт канала «никогда не бросает» должен выполняться всегда.
            String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            log.warn("[TELEGRAM] ошибка отправки в chat_id {}: {}", chatId, reason);
            return new SendResult(name(), false, "telegram api error: " + reason);
        }
    }

    private String resolveChatId(NotificationRequest request) {
        if (request.recipientChatId() != null && !request.recipientChatId().isBlank()) {
            return request.recipientChatId();
        }
        if (request.clientId() != null) {
            String linked = linkService.resolveChatId(request.clientId()).orElse(null);
            if (linked != null) {
                return linked;
            }
        }
        return properties.getTelegram().getChatId();
    }
}
