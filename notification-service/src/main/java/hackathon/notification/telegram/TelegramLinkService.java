package hackathon.notification.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Реестр связок «пользователь приложения → chat_id Telegram».
 *
 * Связка создаётся, когда пользователь кликает глубокую ссылку
 * https://t.me/<бот>?start=<userId> и Telegram присылает боту /start <userId>
 * (см. TelegramUpdatesPoller).
 *
 * Хранилище в памяти: после перезапуска сервиса пользователю нужно
 * перейти по ссылке ещё раз (для демо приемлемо).
 */
@Service
public class TelegramLinkService {

    private static final Logger log = LoggerFactory.getLogger(TelegramLinkService.class);

    private final Map<Long, String> chatIdsByUserId = new ConcurrentHashMap<>();

    /** Связывает пользователя с chat_id (повторная связка перезаписывает). */
    public void link(Long userId, String chatId) {
        String previous = chatIdsByUserId.put(userId, chatId);
        log.info("Telegram-привязка: userId={} → chat_id={}{}",
                userId, chatId, previous == null ? "" : " (был " + previous + ")");
    }

    /** Возвращает chat_id пользователя, если он привязан. */
    public Optional<String> resolveChatId(Long userId) {
        return Optional.ofNullable(chatIdsByUserId.get(userId));
    }

    /** Количество привязанных пользователей (для отладки/демо). */
    public int size() {
        return chatIdsByUserId.size();
    }
}
