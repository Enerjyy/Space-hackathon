package com.enerjy.bankService.chat.web;

import com.enerjy.bankService.chat.ChatChannel;
import com.enerjy.bankService.chat.MessageListener;
import com.enerjy.bankService.chat.model.ChatMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Веб-канал чата (ADR-5): ещё одна реализация {@link ChatChannel} поверх того же
 * интерфейса, что и Telegram. Входящие сообщения принимает {@link ChatController}
 * и передаёт сюда через {@link #receive(String, String)}; каждое сообщение
 * прогоняется через общий {@link MessageListener} (AgentMessageHandler ->
 * AgentOrchestrator) — веб не знает про оркестратор, как и Telegram.
 *
 * <p>Ответы не «эхо»: они возвращаются оркестратором и складываются в
 * in-memory-транскрипт на чат, который веб-клиент забирает через
 * {@code GET /api/chat/messages?chatId=...}. Этого достаточно для демо и для
 * доказательства, что веб подключён через тот же интерфейс, а не отдельным путём.
 */
@Slf4j
@Component
public class WebChatChannel implements ChatChannel {

    /** Транскрипт на чат: user/agent сообщения в порядке поступления. */
    private final Map<String, List<ChatMessage>> transcripts = new ConcurrentHashMap<>();

    private volatile MessageListener listener;

    @Override
    public String name() {
        return "web";
    }

    @Override
    public void start(MessageListener listener) {
        this.listener = listener;
        log.info("Веб-канал запущен (REST /api/chat, ADR-5)");
    }

    @Override
    public void stop() {
        this.listener = null;
        log.info("Веб-канал остановлен");
    }

    /**
     * Принять входящее веб-сообщение: положить в транскрипт и прогнать через
     * общий слушатель (тот же путь, что и Telegram).
     */
    public void receive(String chatId, String text) {
        if (chatId == null || chatId.isBlank() || text == null || text.isBlank()) {
            return;
        }
        transcripts.computeIfAbsent(chatId, k -> new ArrayList<>())
                .add(new ChatMessage(chatId, null, "web-user", text, Instant.now()));
        MessageListener current = this.listener;
        if (current == null) {
            log.warn("Веб-канал: слушатель не готов, сообщение не обработано");
            return;
        }
        try {
            current.onMessage(new ChatMessage(chatId, null, "web-user", text, Instant.now()), this);
        } catch (Exception e) {
            log.error("Веб-канал: сбой обработки сообщения", e);
            send(chatId, "Внутренняя ошибка агента, попробуйте ещё раз.");
        }
    }

    /** Отправить ответ в веб-чат (складывается в транскрипт; реально «доставляет»
     *  веб-клиенту через GET-опрос транскрипта). */
    @Override
    public void send(String chatId, String text) {
        transcripts.computeIfAbsent(chatId, k -> new ArrayList<>())
                .add(new ChatMessage(chatId, null, "web-agent", text, Instant.now()));
    }

    /** Транскрипт чата (копия) — для веб-клиента. */
    public List<ChatMessage> transcript(String chatId) {
        return transcripts.getOrDefault(chatId, List.of());
    }
}