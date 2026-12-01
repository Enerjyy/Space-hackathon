package hackathon.notification.trigger;

import hackathon.notification.channel.NotificationChannel;
import hackathon.notification.dto.EventType;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;
import hackathon.notification.service.MessageTemplateService;
import hackathon.notification.service.NotificationDispatcher;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TriggerSourceWiringTest {

    /** Fake-триггер: запоминает, был ли вызван start() и какой listener пришёл. */
    static class RecordingTrigger implements TriggerSource {
        final AtomicBoolean started = new AtomicBoolean(false);
        volatile Consumer<NotificationRequest> listener;

        @Override
        public void start(Consumer<NotificationRequest> listener) {
            this.listener = listener;
            started.set(true);
        }
    }

    /** Fake-канал: считает отправки. */
    static class CountingChannel implements NotificationChannel {
        final AtomicInteger sendCount = new AtomicInteger();

        @Override
        public String name() {
            return "counting";
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public SendResult send(String text, NotificationRequest request) {
            sendCount.incrementAndGet();
            return new SendResult(name(), true, null);
        }
    }

    @Test
    void runStartsEveryTriggerSourceAndWiresThemToDispatcher() {
        RecordingTrigger first = new RecordingTrigger();
        RecordingTrigger second = new RecordingTrigger();
        CountingChannel channel = new CountingChannel();
        NotificationDispatcher dispatcher = new NotificationDispatcher(
                new MessageTemplateService(), List.of(channel));
        TriggerSourceWiring wiring = new TriggerSourceWiring(List.of(first, second), dispatcher);

        wiring.run(null);

        assertTrue(first.started.get(), "start() не вызван у первого триггера");
        assertTrue(second.started.get(), "start() не вызван у второго триггера");

        // Listener, полученный триггером, ведёт в диспетчер — событие доходит до канала.
        first.listener.accept(new NotificationRequest(
                null, EventType.CUSTOM, null, null, Map.of("text", "через проводник")));
        assertEquals(1, channel.sendCount.get());
    }
}
