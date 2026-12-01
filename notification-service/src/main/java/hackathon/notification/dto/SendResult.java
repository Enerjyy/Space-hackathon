package hackathon.notification.dto;

/**
 * Результат отправки в один канал.
 *
 * @param channel имя канала (telegram / sms-stub)
 * @param success успех ли отправка
 * @param error   причина неудачи (null при успехе)
 */
public record SendResult(String channel, boolean success, String error) {
}
