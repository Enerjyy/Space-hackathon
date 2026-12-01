package com.enerjy.bankService.chat.telegram;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки Telegram-канала.
 * Токен берётся из переменной окружения TELEGRAM_BOT_TOKEN.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "telegram.bot")
public class TelegramProperties {

    /** Включён ли приём сообщений из Telegram. */
    private boolean enabled = true;

    /** Токен бота от @BotFather. */
    private String token = "";
}
