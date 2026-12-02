package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.agent.AgentOrchestrator;
import com.enerjy.bankService.chat.dto.MessageDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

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
            // Колбэки клавиатур (меню и т.п.) — это UI-флоу старого движка.
            return legacyEngine.reply(ctx);
        }
        String text = ctx.userText() == null ? "" : ctx.userText().trim();
        if (text.isEmpty()) {
            return legacyEngine.reply(ctx);
        }
        String chatKey = "web-conv:" + ctx.userId();
        String answer = orchestrator.handleText(channel, chatKey, text);
        return new AssistantReply(
                answer,
                null,
                List.of(List.of(
                        new MessageDto.KeyboardButtonDto("menu", "В меню", "callback", "menu", null)
                ))
        );
    }
}
