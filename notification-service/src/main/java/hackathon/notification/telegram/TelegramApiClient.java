package hackathon.notification.telegram;

import com.fasterxml.jackson.annotation.JsonProperty;
import hackathon.notification.config.NotificationProperties;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

/**
 * HTTP-обёртка над Telegram Bot API (sendMessage, getUpdates).
 * Общая для канала уведомлений и поллера входящих обновлений.
 */
@Component
public class TelegramApiClient {

    private final NotificationProperties properties;
    private final RestClient restClient;

    /** Запрос отправки сообщения (см. sendMessage). */
    record SendMessageBody(@JsonProperty("chat_id") String chatId, @JsonProperty("text") String text) {
    }

    /** Один апдейт от Telegram. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    record TelegramUpdate(@JsonProperty("update_id") long updateId, Message message) {
    }

    /** Сообщение в апдейте. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    record Message(Chat chat, String text) {
    }

    /** Чат сообщения. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    record Chat(long id) {
    }

    /** Тело ответа getUpdates. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    record GetUpdatesResponse(List<TelegramUpdate> result) {
    }

    public TelegramApiClient(NotificationProperties properties) {
        this.properties = properties;
        java.net.http.HttpClient httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofMillis(properties.getTelegram().getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(java.time.Duration.ofMillis(properties.getTelegram().getResponseTimeoutMs()));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    /** POST {apiUrl}/bot{token}/sendMessage. Бросает RuntimeException при ошибке сети/API. */
    public void sendMessage(String chatId, String text) {
        restClient.post()
                .uri(properties.getTelegram().getApiUrl() + "/bot{token}/sendMessage", token())
                .body(new SendMessageBody(chatId, text))
                .retrieve()
                .toBodilessEntity();
    }

    /** GET {apiUrl}/bot{token}/getUpdates?offset=... */
    public List<TelegramUpdate> getUpdates(long offset) {
        GetUpdatesResponse response = restClient.get()
                .uri(properties.getTelegram().getApiUrl() + "/bot{token}/getUpdates?offset={offset}",
                        token(), offset)
                .retrieve()
                .body(GetUpdatesResponse.class);
        return response == null || response.result() == null ? List.of() : response.result();
    }

    private String token() {
        return properties.getTelegram().getBotToken();
    }
}
