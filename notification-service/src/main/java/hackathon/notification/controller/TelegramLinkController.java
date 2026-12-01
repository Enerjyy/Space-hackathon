package hackathon.notification.controller;

import hackathon.notification.config.NotificationProperties;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Ссылка онбординга для PWA: приложение показывает пользователю кнопку
 * «Включить уведомления в Telegram» с этой ссылкой. Пользователь кликает,
 * Telegram открывает чат с ботом и шлёт ему /start <userId> — сервис
 * запоминает связку userId → chat_id (см. TelegramUpdatesPoller),
 * и дальше уведомления для этого userId приходят в личный чат.
 */
@RestController
public class TelegramLinkController {

    private final NotificationProperties properties;

    public TelegramLinkController(NotificationProperties properties) {
        this.properties = properties;
    }

    /** Тело ответа: {"link": "https://t.me/<бот>?start=<userId>"} */
    record LinkResponse(String link) {
    }

    /** Тело ошибки: {"message": "..."} */
    record ErrorResponse(String message) {
    }

    @GetMapping("/api/v1/telegram/link")
    public ResponseEntity<Object> link(@RequestParam long userId) {
        String username = properties.getTelegram().getBotUsername();
        if (username == null || username.isBlank()) {
            return ResponseEntity.badRequest().body(
                    new ErrorResponse("не задан notification.telegram.bot-username в конфигурации"));
        }
        return ResponseEntity.ok(new LinkResponse("https://t.me/" + username + "?start=" + userId));
    }
}
