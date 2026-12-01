package hackathon.notification.service;

import hackathon.notification.channel.NotificationChannel;
import hackathon.notification.dto.EventType;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.NotificationReport;
import hackathon.notification.dto.SendResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationDispatcherTest {

    /** Fake-канал: фиксирует полученный текст, управляемый флаг включённости. */
    static class FakeChannel implements NotificationChannel {
        private final boolean enabled;
        private String lastText;
        private int sendCount;

        FakeChannel(boolean enabled) {
            this.enabled = enabled;
        }

        @Override
        public String name() {
            return "fake-" + enabled;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public SendResult send(String text, NotificationRequest request) {
            sendCount++;
            lastText = text;
            return new SendResult(name(), true, null);
        }
    }

    private NotificationRequest customRequest() {
        return new NotificationRequest(2000000030L, EventType.CUSTOM, null, null,
                Map.of("text", "проверка диспетчера"));
    }

    @Test
    void notifySendsOnlyToEnabledChannels() {
        FakeChannel enabled = new FakeChannel(true);
        FakeChannel disabled = new FakeChannel(false);
        NotificationDispatcher dispatcher = new NotificationDispatcher(
                new MessageTemplateService(), List.of(enabled, disabled));

        NotificationReport report = dispatcher.notify(customRequest());

        assertEquals(1, enabled.sendCount);
        assertEquals("проверка диспетчера", enabled.lastText);
        assertEquals(0, disabled.sendCount);
        assertEquals(1, report.results().size());
        assertEquals("fake-true", report.results().get(0).channel());
    }

    @Test
    void notifyWithAllChannelsDisabledReturnsEmptyResults() {
        NotificationDispatcher dispatcher = new NotificationDispatcher(
                new MessageTemplateService(),
                List.of(new FakeChannel(false)));

        NotificationReport report = dispatcher.notify(customRequest());

        assertTrue(report.results().isEmpty());
        assertEquals("проверка диспетчера", report.text());
    }

    @Test
    void notifySurvivesChannelThrowingRuntimeExceptionAndOtherChannelsStillReceive() {
        NotificationChannel throwing = new NotificationChannel() {
            @Override
            public String name() {
                return "throwing";
            }

            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public SendResult send(String text, NotificationRequest request) {
                throw new IllegalStateException("провайдер неожиданно упал");
            }
        };
        FakeChannel healthy = new FakeChannel(true);
        NotificationDispatcher dispatcher = new NotificationDispatcher(
                new MessageTemplateService(), List.of(throwing, healthy));

        NotificationReport report = dispatcher.notify(customRequest());

        // Упавший канал отражён в отчёте как неудача, а не уронил весь запрос...
        assertEquals(2, report.results().size());
        SendResult throwingResult = report.results().get(0);
        assertEquals("throwing", throwingResult.channel());
        assertFalse(throwingResult.success());
        assertTrue(throwingResult.error() != null && throwingResult.error().startsWith("unexpected"),
                "error=" + throwingResult.error());
        // ...и уведомление не потеряно для остальных каналов.
        assertEquals(1, healthy.sendCount);
    }
}
