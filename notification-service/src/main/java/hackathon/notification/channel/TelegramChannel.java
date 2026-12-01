package hackathon.notification.channel;

import hackathon.notification.config.NotificationProperties;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Реальная отправка сообщений через Telegram Bot API:
 * POST {apiUrl}/bot{token}/sendMessage с JSON {"chat_id": "...", "text": "..."}.
 *
 * Токен и chat_id задаются в application.yml (notification.telegram.*).
 * Никогда не пробрасывает исключения: неудача = SendResult(false, причина).
 */
@Component
public class TelegramChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(TelegramChannel.class);

    /** Тело запроса к Telegram Bot API. */
    record TelegramMessage(String chat_id, String text) {
    }

    private final NotificationProperties properties;
    private final RestClient restClient;

    public TelegramChannel(NotificationProperties properties) {
        this.properties = properties;
        java.net.http.HttpClient httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofMillis(properties.getTelegram().getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(java.time.Duration.ofMillis(properties.getTelegram().getResponseTimeoutMs()));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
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
        String chatId = request.recipientChatId() != null && !request.recipientChatId().isBlank()
                ? request.recipientChatId()
                : properties.getTelegram().getChatId();
        if (chatId == null || chatId.isBlank()) {
            return new SendResult(name(), false, "chat id not configured");
        }
        try {
            restClient.post()
                    .uri(properties.getTelegram().getApiUrl() + "/bot{token}/sendMessage", botToken)
                    .body(new TelegramMessage(chatId, text))
                    .retrieve()
                    .toBodilessEntity();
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
}
