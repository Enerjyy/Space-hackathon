package com.enerjy.bankService.chat;

/**
 * Способ отправить сообщение пользователю в конкретном канале.
 * Реализации: Telegram-бот сейчас, свой движок чата потом.
 */
public interface MessageSender {

    void send(String chatId, String text);
}
