package hackathon.notification.trigger;

import hackathon.notification.dto.NotificationRequest;

import java.util.function.Consumer;

/**
 * Источник триггеров уведомлений.
 *
 * Сейчас единственная реализация — заглушка (ScheduledStubTrigger).
 * Когда появится реальный триггер (поллер статусов документов банковского API,
 * вебхук и т.п.) — достаточно написать новый класс, реализующий этот интерфейс,
 * и зарегистрировать listener: остальной код не меняется.
 */
public interface TriggerSource {

    /** Регистрирует слушателя событий. Вызывается один раз при старте. */
    void start(Consumer<NotificationRequest> listener);
}
