package com.enerjy.bankService.chat;

/**
 * Канал общения с пользователем: умеет получать сообщения (отдаёт их слушателю)
 * и отправлять ответы.
 * Сегодня реализация — Telegram; чтобы перейти на свой движок чата,
 * достаточно добавить ещё одну реализацию этого интерфейса.
 */
public interface ChatChannel extends MessageSender {

    /** Уникальное имя канала, например "telegram". */
    String name();

    /** Запускает приём сообщений и передаёт их слушателю. */
    void start(MessageListener listener);

    /** Останавливает приём сообщений. */
    void stop();
}
