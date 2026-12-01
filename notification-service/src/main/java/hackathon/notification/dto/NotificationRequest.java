package hackathon.notification.dto;

import jakarta.validation.constraints.NotNull;

import java.util.Map;

/**
 * Запрос на отправку уведомления.
 *
 * @param clientId       идентификатор клиента (для логирования/будущих расширений)
 * @param eventType      тип события — определяет шаблон сообщения
 * @param recipientChatId chat_id Telegram; null/пусто — берётся из конфига
 * @param recipientPhone  телефон получателя SMS; null — «(не указан)»
 * @param payload        данные события (ключи зависят от eventType), может быть null
 */
public record NotificationRequest(
        Long clientId,
        @NotNull EventType eventType,
        String recipientChatId,
        String recipientPhone,
        Map<String, String> payload) {
}
