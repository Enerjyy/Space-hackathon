package hackathon.notification.channel;

import hackathon.notification.config.NotificationProperties;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * SMS-ЗАГЛУШКА: не отправляет реальные SMS, пишет текст в лог с пометкой [SMS-STUB].
 * Для реальной отправки достаточно написать новый класс, реализующий NotificationChannel,
 * с интеграцией к SMS-провайдеру, и заменить/добавить этот бин.
 */
@Component
public class SmsChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(SmsChannel.class);

    private final NotificationProperties properties;

    public SmsChannel(NotificationProperties properties) {
        this.properties = properties;
    }

    @Override
    public String name() {
        return "sms-stub";
    }

    @Override
    public boolean isEnabled() {
        return properties.getSms().isEnabled();
    }

    @Override
    public SendResult send(String text, NotificationRequest request) {
        String phone = request.recipientPhone() == null || request.recipientPhone().isBlank()
                ? "(не указан)"
                : request.recipientPhone();
        log.info("[SMS-STUB] to {}: {}", phone, text);
        return new SendResult(name(), true, null);
    }
}
