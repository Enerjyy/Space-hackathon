package hackathon.notification.trigger;

import hackathon.notification.service.NotificationDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Проводник: при старте приложения подключает КАЖДЫЙ TriggerSource к диспетчеру.
 *
 * Благодаря ему реальный триггер (поллер документов/баланса, вебхук)
 * подключается одним новым классом с аннотацией @Component — больше ничего
 * менять не нужно: здесь он получит listener.
 */
@Component
public class TriggerSourceWiring implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TriggerSourceWiring.class);

    private final List<TriggerSource> triggerSources;
    private final NotificationDispatcher dispatcher;

    public TriggerSourceWiring(List<TriggerSource> triggerSources, NotificationDispatcher dispatcher) {
        this.triggerSources = triggerSources;
        this.dispatcher = dispatcher;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (TriggerSource source : triggerSources) {
            source.start(dispatcher::notify);
            log.info("Триггер {} подключён к диспетчеру уведомлений",
                    source.getClass().getSimpleName());
        }
    }
}
