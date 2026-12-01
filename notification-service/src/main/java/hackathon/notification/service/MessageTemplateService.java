package hackathon.notification.service;

import hackathon.notification.dto.EventType;
import hackathon.notification.dto.NotificationRequest;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Формирует текст уведомления по типу события и данным из payload.
 * Отсутствующие поля подставляются как «—».
 */
@Service
public class MessageTemplateService {

    private static final String PLACEHOLDER = "—";
    private static final String CUSTOM_DEFAULT_TEXT = "🔔 Уведомление.";

    public String render(NotificationRequest request) {
        Map<String, String> payload = request.payload() == null ? Map.of() : request.payload();
        return switch (request.eventType()) {
            case DOC_STATUS_CHANGED -> "📄 Документ №%s от %s сменил статус на «%s».".formatted(
                    field(payload, "docNumber"),
                    field(payload, "docDate"),
                    field(payload, "status"));
            case BALANCE_CHANGED -> "💰 Счёт %s: баланс %s → %s %s.".formatted(
                    field(payload, "account"),
                    field(payload, "oldBalance"),
                    field(payload, "newBalance"),
                    field(payload, "currency"));
            case SIGN_REQUIRED -> "✍️ Документ №%s ожидает подписания до %s.".formatted(
                    field(payload, "docNumber"),
                    field(payload, "deadline"));
            case CUSTOM -> {
                String text = payload.get("text");
                yield text == null || text.isBlank() ? CUSTOM_DEFAULT_TEXT : text;
            }
        };
    }

    private String field(Map<String, String> payload, String key) {
        String value = payload.get(key);
        return value == null || value.isBlank() ? PLACEHOLDER : value;
    }
}
