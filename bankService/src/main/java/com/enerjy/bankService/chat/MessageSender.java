package com.enerjy.bankService.chat;

/**
 * Способ отправить сообщение пользователю в конкретном канале.
 * Реализации: Telegram-бот сейчас, свой движок чата потом.
 */
public interface MessageSender {

    void send(String chatId, String text);

    /**
     * Кнопки выбора (ADR-17): каналы рендерят по-своему — Telegram шлёт
     * reply-keyboard (label = текст кнопки), каналы без клавиатур просто
     * игнорируют подписи (нумерованный список в тексте остаётся ответом).
     */
    default void send(String chatId, String text, java.util.List<String> replyLabels) {
        send(chatId, text);
    }
}
