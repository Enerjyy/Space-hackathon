package hackathon.notification.controller;

import hackathon.notification.dto.NotificationReport;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.service.NotificationDispatcher;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Универсальная точка входа для уведомлений.
 *
 * Пока реального триггера нет, этот эндпоинт — заглушка триггера:
 * дёрните его curl-ом или из приложения, и уведомление уйдёт
 * во все включённые каналы.
 */
@RestController
@RequestMapping("/api/v1")
public class NotificationController {

    private final NotificationDispatcher dispatcher;

    public NotificationController(NotificationDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @PostMapping("/notify")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public NotificationReport notify(@Valid @RequestBody NotificationRequest request) {
        return dispatcher.notify(request);
    }
}
