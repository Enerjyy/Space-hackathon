package com.enerjy.bankService.chat.model;

import java.time.Instant;

/**
 * Платформо-независимое сообщение чата.
 * Единственная модель, через которую общаются канал (Telegram, веб-чат и т.д.)
 * и обработчик (будущий движок чата).
 */
public record ChatMessage(
        String chatId,
        String senderId,
        String senderName,
        String text,
        Instant receivedAt
) {
}
