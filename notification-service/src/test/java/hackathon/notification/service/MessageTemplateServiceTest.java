package hackathon.notification.service;

import hackathon.notification.dto.EventType;
import hackathon.notification.dto.NotificationRequest;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MessageTemplateServiceTest {

    private final MessageTemplateService service = new MessageTemplateService();

    private NotificationRequest request(EventType type, Map<String, String> payload) {
        return new NotificationRequest(2000000030L, type, "123456", "375291112233", payload);
    }

    @Test
    void docStatusChangedWithFullPayloadRendersExactText() {
        Map<String, String> payload = Map.of(
                "docNumber", "2026136",
                "docDate", "20.11.2026",
                "status", "Исполнен"
        );
        String text = service.render(request(EventType.DOC_STATUS_CHANGED, payload));
        assertEquals("📄 Документ №2026136 от 20.11.2026 сменил статус на «Исполнен».", text);
    }

    @Test
    void docStatusChangedWithEmptyPayloadSubstitutesPlaceholders() {
        String text = service.render(request(EventType.DOC_STATUS_CHANGED, Map.of()));
        assertEquals("📄 Документ №— от — сменил статус на «—».", text);
    }

    @Test
    void docStatusChangedWithNullPayloadSubstitutesPlaceholders() {
        String text = service.render(request(EventType.DOC_STATUS_CHANGED, null));
        assertEquals("📄 Документ №— от — сменил статус на «—».", text);
    }

    @Test
    void balanceChangedWithFullPayloadRendersExactText() {
        Map<String, String> payload = Map.of(
                "account", "BY02BPSB30121962750139330010",
                "oldBalance", "24950.00",
                "newBalance", "12475.00",
                "currency", "BYN"
        );
        String text = service.render(request(EventType.BALANCE_CHANGED, payload));
        assertEquals("💰 Счёт BY02BPSB30121962750139330010: баланс 24950.00 → 12475.00 BYN.", text);
    }

    @Test
    void signRequiredWithFullPayloadRendersExactText() {
        Map<String, String> payload = Map.of(
                "docNumber", "2026112",
                "deadline", "25.11.2026"
        );
        String text = service.render(request(EventType.SIGN_REQUIRED, payload));
        assertEquals("✍️ Документ №2026112 ожидает подписания до 25.11.2026.", text);
    }

    @Test
    void customUsesTextFromPayload() {
        Map<String, String> payload = new HashMap<>();
        payload.put("text", "🔔 Тестовое уведомление");
        String text = service.render(request(EventType.CUSTOM, payload));
        assertEquals("🔔 Тестовое уведомление", text);
    }

    @Test
    void customWithoutTextFallsBackToDefault() {
        String text = service.render(request(EventType.CUSTOM, Map.of()));
        assertEquals("🔔 Уведомление.", text);
    }
}
