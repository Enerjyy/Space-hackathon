package com.enerjy.bankService.agent;

import java.util.List;

/**
 * Структурированный ответ оркестратора (ADR-17, Этап 3): текст + кнопки.
 * Мост «оркестратор → клавиатура»: оркестратор каналов не знает (ADR-5),
 * каналы рендерят сами — web сохраняет кнопки в {@code chat_message.keyboard_json},
 * Telegram отправляет reply-keyboard (label кнопки = её текст).
 */
public record AgentReply(String text, List<Button> buttons) {

    /** Кнопка выбора: label = её текст (reply), payload — машинный адрес (callback). */
    public record Button(String id, String label, String payload) {
    }

    public static AgentReply text(String text) {
        return new AgentReply(text, List.of());
    }

    public boolean hasButtons() {
        return buttons != null && !buttons.isEmpty();
    }
}
