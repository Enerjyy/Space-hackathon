package hackathon.notification.trigger;

import hackathon.notification.config.NotificationProperties;
import hackathon.notification.dto.EventType;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.service.MessageTemplateService;
import hackathon.notification.service.NotificationDispatcher;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduledStubTriggerTest {

    private final NotificationProperties properties = new NotificationProperties();

    @Test
    void fireDemoEventSkippedWhenScheduledDisabled() {
        properties.getStub().setScheduledEnabled(false);
        List<NotificationRequest> captured = new ArrayList<>();
        ScheduledStubTrigger trigger = new ScheduledStubTrigger(properties,
                new NotificationDispatcher(new MessageTemplateService(), List.of()));
        trigger.start(captured::add);

        trigger.fireDemoEvent();

        assertTrue(captured.isEmpty());
    }

    @Test
    void fireDemoEventSendsCustomRequestWhenScheduledEnabled() {
        properties.getStub().setScheduledEnabled(true);
        List<NotificationRequest> captured = new ArrayList<>();
        ScheduledStubTrigger trigger = new ScheduledStubTrigger(properties,
                new NotificationDispatcher(new MessageTemplateService(), List.of()));
        trigger.start(captured::add);

        trigger.fireDemoEvent();

        assertEquals(1, captured.size());
        NotificationRequest request = captured.get(0);
        assertEquals(EventType.CUSTOM, request.eventType());
        String text = request.payload().get("text");
        assertTrue(text != null && text.startsWith("🔔 Тестовое уведомление (заглушка триггера), время "), text);
    }
}
