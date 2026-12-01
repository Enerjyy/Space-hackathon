package hackathon.notification.trigger;

import hackathon.notification.config.NotificationProperties;
import hackathon.notification.dto.EventType;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.service.NotificationDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.function.Consumer;

/**
 * ТРИГГЕР-ЗАГЛУШКА: раз в notification.stub.interval-ms генерирует тестовое
 * событие CUSTOM. Включается флагом notification.stub.scheduled-enabled.
 *
 * Реальный триггер (поллер документов/баланса, вебхук) подставляется новым
 * классом, реализующим TriggerSource, без изменения остального кода.
 */
@Component
public class ScheduledStubTrigger implements TriggerSource {

    private static final Logger log = LoggerFactory.getLogger(ScheduledStubTrigger.class);
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final NotificationProperties properties;
    private volatile Consumer<NotificationRequest> listener = request -> {
    };

    public ScheduledStubTrigger(NotificationProperties properties, NotificationDispatcher dispatcher) {
        this.properties = properties;
        start(dispatcher::notify);
    }

    @Override
    public void start(Consumer<NotificationRequest> listener) {
        this.listener = listener;
    }

    @Scheduled(fixedDelayString = "${notification.stub.interval-ms:30000}")
    void fireDemoEvent() {
        if (!properties.getStub().isScheduledEnabled()) {
            return;
        }
        String time = LocalTime.now().format(TIME_FORMAT);
        NotificationRequest request = new NotificationRequest(
                null, EventType.CUSTOM, null, null,
                Map.of("text", "🔔 Тестовое уведомление (заглушка триггера), время " + time));
        log.info("STUB-триггер: demo-событие в {}", time);
        listener.accept(request);
    }
}
