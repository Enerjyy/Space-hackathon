package com.enerjy.bankService.chat.web;

import com.enerjy.bankService.chat.ChatChannel;
import com.enerjy.bankService.chat.model.ChatMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * REST-эндпоинт веб-канала (ADR-5). Входящие сообщения уходят в
 * {@link WebChatChannel} — тот же интерфейс {@link ChatChannel}, что и Telegram;
 * дальше общий {@link com.enerjy.bankService.chat.MessageListener} прогоняет их
 * через оркестратор. Ответы забираются из транскрипта чата (GET).
 *
 * <p>Это НЕ эхо: веб подключён к оркестратору через тот же канальный интерфейс,
 * а не отдельным путём.
 */
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {

    private final WebChatChannel web;
    private final List<ChatChannel> channels;

    public record SendMessageRequest(String chatId, String text) {
    }

    @PostMapping("/messages")
    public Map<String, Object> send(@RequestBody SendMessageRequest request) {
        if (request.chatId() == null || request.text() == null || request.text().isBlank()) {
            return Map.of("ok", false, "error", "chatId и text обязательны");
        }
        web.receive(request.chatId(), request.text());
        return Map.of("ok", true);
    }

    /** Транскрипт веб-чата (ответы агента + сообщения пользователя). */
    @GetMapping("/messages")
    public List<ChatMessage> messages(@RequestParam String chatId) {
        return web.transcript(chatId);
    }

    @GetMapping("/channels")
    public List<String> channels() {
        return channels.stream().map(ChatChannel::name).toList();
    }
}