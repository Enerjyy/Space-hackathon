package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.agent.AgentOrchestrator;
import com.enerjy.bankService.agent.AgentReply;
import com.enerjy.bankService.chat.dto.MessageDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Мост веб-канала на оркестратора агента (ADR-5): свободный текст прогоняется
 * через {@link AgentOrchestrator#handleText} — тот же путь, что и Telegram
 * (инструменты агента, новые интенты BALANCE/LIST_* /CREATE_DOCUMENT).
 * Колбэки кнопок меню остаются старому {@link MockAssistantEngine} — он отвечает
 * за UI-флоу веб-приложения.
 *
 * <p>Включается только свойством {@code chat.agent-engine.enabled=true}
 * (в docker-compose — CHAT_AGENT_ENGINE_ENABLED), локальная регрессия старого
 * UI-движка не задета.
 */
@Component
@jakarta.annotation.Priority(0)
@ConditionalOnProperty(name = "chat.agent-engine.enabled", havingValue = "true")
public class AgentAssistantEngine implements AssistantEngine {

    private final AgentOrchestrator orchestrator;
    private final MockAssistantEngine legacyEngine;

    public AgentAssistantEngine(
            AgentOrchestrator orchestrator,
            MockAssistantEngine legacyEngine,
            @Value("${chat.agent-engine.channel:web}") String channel) {
        this.orchestrator = orchestrator;
        this.legacyEngine = legacyEngine;
        this.channel = channel;
    }

    private final String channel;

    @Override
    public AssistantReply reply(ConversationContext ctx) {
        if (ctx.callbackPayload() != null) {
            // ADR-17: выбор из кнопок поиска идёт оркестратору (callback-путь),
            // остальные колбэки клавиатур (меню и т.п.) — UI-флоу старого движка.
            if (ctx.callbackPayload().startsWith("search.pick:")) {
                AgentReply pick = orchestrator.handlePickCallback(
                        channel, chatKey(ctx), ctx.callbackPayload());
                return new AssistantReply(pick.text(), null, menuKeyboard());
            }
            return legacyEngine.reply(ctx);
        }
        String text = ctx.userText() == null ? "" : ctx.userText().trim();
        if (text.isEmpty()) {
            return legacyEngine.reply(ctx);
        }
        AgentReply reply = orchestrator.handleTextReply(channel, chatKey(ctx), text);
        // Мост «оркестратор → клавиатура» (ADR-17): кнопки выбора сохраняются
        // в keyboard_json; reply-кнопка (текст = label) идёт тем же путём.
        List<List<MessageDto.KeyboardButtonDto>> keyboard = new ArrayList<>();
        for (AgentReply.Button button : reply.buttons()) {
            keyboard.add(List.of(new MessageDto.KeyboardButtonDto(
                    button.id(), button.label(), "callback", button.payload(), null)));
        }
        keyboard.addAll(menuKeyboard());
        return new AssistantReply(reply.text(), null, keyboard);
    }

    private List<List<MessageDto.KeyboardButtonDto>> menuKeyboard() {
        return List.of(List.of(
                new MessageDto.KeyboardButtonDto("menu", "В меню", "callback", "menu", null)
        ));
    }

    private String chatKey(ConversationContext ctx) {
        return "web-conv:" + ctx.userId();
    }
}
