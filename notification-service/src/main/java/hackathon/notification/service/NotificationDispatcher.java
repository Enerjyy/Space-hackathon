package hackathon.notification.service;

import hackathon.notification.channel.NotificationChannel;
import hackathon.notification.dto.NotificationReport;
import hackathon.notification.dto.NotificationRequest;
import hackathon.notification.dto.SendResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Ядро сервиса: формирует текст по шаблону и рассылает его
 * по всем включённым каналам, собирая отчёт.
 */
@Service
public class NotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

    private final MessageTemplateService templateService;
    private final List<NotificationChannel> channels;

    public NotificationDispatcher(MessageTemplateService templateService,
                                  List<NotificationChannel> channels) {
        this.templateService = templateService;
        this.channels = channels;
    }

    public NotificationReport notify(NotificationRequest request) {
        String text = templateService.render(request);
        List<SendResult> results = new ArrayList<>();
        for (NotificationChannel channel : channels) {
            if (!channel.isEnabled()) {
                continue;
            }
            results.add(channel.send(text, request));
        }
        log.info("Уведомление (clientId={}): отправлено в {}/{} включённых каналов",
                request.clientId(), results.size(), channels.size());
        return new NotificationReport(text, List.copyOf(results));
    }
}
