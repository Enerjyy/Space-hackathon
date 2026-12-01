package hackathon.notification.channel;

import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;

/**
 * Канал доставки уведомления (Telegram, SMS, ...).
 * Новый канал = один класс, реализующий этот интерфейс, и бин в конфигурации.
 */
public interface NotificationChannel {

    /** Имя канала для отчётов и логов (например "telegram", "sms-stub"). */
    String name();

    /** Включён ли канал сейчас (канал сам читает свою конфигурацию). */
    boolean isEnabled();

    /**
     * Отправляет текст получателю из запроса.
     * Никогда не пробрасывает исключения наружу — неудача возвращается как SendResult(false, ...).
     */
    SendResult send(String text, NotificationRequest request);
}
