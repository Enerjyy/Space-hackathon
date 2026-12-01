package hackathon.notification.dto;

import java.util.List;

/**
 * Отчёт об обработке одного запроса уведомления.
 *
 * @param text    сформированный текст сообщения
 * @param results результаты отправки по каждому включённому каналу
 */
public record NotificationReport(String text, List<SendResult> results) {
}
