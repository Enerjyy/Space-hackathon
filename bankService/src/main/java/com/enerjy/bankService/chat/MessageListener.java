package com.enerjy.bankService.chat;

import com.enerjy.bankService.chat.model.ChatMessage;

/**
 * Точка входа для входящих сообщений из любого канала.
 * Сейчас здесь эхо-обработчик; позже на его место встанет движок чата.
 */
public interface MessageListener {

    /**
     * @param message входящее сообщение (платформо-независимое)
     * @param reply   отправитель ответов в тот же канал, откуда пришло сообщение
     */
    void onMessage(ChatMessage message, MessageSender reply);
}
