package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.dto.MessageDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
@Primary
public class MockAssistantEngine implements AssistantEngine {
    private final String allowedLinkHosts;

    public MockAssistantEngine(@Value("${chat.allowed-link-hosts:example.com,enerjy.example}") String allowedLinkHosts) {
        this.allowedLinkHosts = allowedLinkHosts;
    }

    @Override
    public AssistantReply reply(ConversationContext ctx) {
        String input = ctx.userText();
        String callback = ctx.callbackPayload();

        // Handle callback payloads
        if (callback != null) {
            return handleCallback(callback);
        }

        // Явная команда важнее «первого сообщения»: «баланс» в первом же
        // сообщении должен показать баланс, а не приветствие.
        if (isGreeting(input)) {
            return greeting();
        }

        if (containsAny(input, "баланс", "balance")) {
            return balance();
        }
        
        if (containsAny(input, "трат", "потрат", "расход", "спенд")) {
            return spendMonth();
        }
        
        if (containsAny(input, "перевод", "transfer")) {
            return transfer();
        }
        
        if (containsAny(input, "категор", "categories")) {
            return categories();
        }
        
        if (containsAny(input, "меню", "menu", "помощь", "help")) {
            return mainMenu();
        }
        
        return fallback();
    }
    
    private AssistantReply greeting() {
        return new AssistantReply(
            "Привет! Я помогу с картами и счётами. Что хотите сделать?",
            null,
            List.of(
                List.of(
                    button("balance", "Баланс по картам", "callback", "balance", null),
                    button("spend_month", "Траты за месяц", "callback", "spend_month", null)
                ),
                List.of(
                    button("last_ops", "Последние операции", "callback", "last_ops", null),
                    button("help", "Помощь", "reply", "", null)
                )
            )
        );
    }
    
    private AssistantReply balance() {
        return new AssistantReply(
            "На ваших картах доступно 128 540 ₽.",
            new MessageDto.InfoCardDto("Доступно на картах", "128 540 ₽", "•••• 1234"),
            List.of(
                List.of(
                    button("accounts", "Все счета", "callback", "accounts", null),
                    button("last_ops", "Последние операции", "callback", "last_ops", null)
                )
            )
        );
    }
    
    private AssistantReply spendMonth() {
        return new AssistantReply(
            "Ваши траты за ноябрь: 54 320 ₽. Основные статьи — продукты, транспорт, ЖКХ.",
            new MessageDto.InfoCardDto("Траты за ноябрь", "54 320 ₽", "Продукты, транспорт, ЖКХ"),
            List.of(
                List.of(
                    button("categories", "Разбивка по категориям", "callback", "categories", null),
                    button("menu", "В меню", "callback", "menu", null)
                )
            )
        );
    }
    
    private AssistantReply transfer() {
        return new AssistantReply(
            "Перевод 5 000 ₽ на карту •••• 5678. Подтвердить?",
            null,
            List.of(
                List.of(
                    button("confirm", "Да", "callback", "transfer_confirm", null),
                    button("cancel", "Отмена", "reply", "", null)
                )
            )
        );
    }
    
    private AssistantReply handleCallback(String callback) {
        return switch (callback) {
            case "balance" -> balance();
            case "spend_month" -> spendMonth();
            case "last_ops" -> new AssistantReply(
                "Последние операции:\n• Магазин — 1 200 ₽\n• Такси — 350 ₽\n• ЖКХ — 4 500 ₽",
                null,
                List.of(List.of(button("menu", "В меню", "callback", "menu", null)))
            );
            case "accounts" -> new AssistantReply(
                "Ваши счета:\n• Карта •••• 1234 — 100 000 ₽\n• Карта •••• 5678 — 28 540 ₽",
                null,
                List.of(List.of(button("menu", "В меню", "callback", "menu", null)))
            );
            case "categories" -> new AssistantReply(
                "Разбивка трат за ноябрь:\n• Продукты — 25 000 ₽\n• Транспорт — 12 000 ₽\n• ЖКХ — 4 500 ₽\n• Разное — 12 820 ₽",
                null,
                List.of(List.of(button("menu", "В меню", "callback", "menu", null)))
            );
            case "transfer_confirm" -> new AssistantReply(
                "Операция подтверждена (демо). Деньги не двигались.",
                null,
                List.of(List.of(button("menu", "В меню", "callback", "menu", null)))
            );
            case "menu" -> mainMenu();
            default -> fallback();
        };
    }
    
    private AssistantReply mainMenu() {
        return greeting();
    }
    
    private AssistantReply categories() {
        return handleCallback("categories");
    }
    
    private AssistantReply fallback() {
        return new AssistantReply(
            "Не совсем понял. Попробуйте: «баланс», «траты», «перевод» или нажмите кнопку меню.",
            null,
            List.of(List.of(button("menu", "В меню", "callback", "menu", null)))
        );
    }
    
    private boolean isGreeting(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase();
        return lower.contains("привет") || lower.contains("здравств") || lower.contains("хай") || lower.contains("hello");
    }
    
    private boolean containsAny(String text, String... keywords) {
        if (text == null) return false;
        String lower = text.toLowerCase();
        for (String kw : keywords) {
            if (lower.contains(kw.toLowerCase())) return true;
        }
        return false;
    }
    
    private MessageDto.KeyboardButtonDto button(String id, String label, String kind, String payload, String href) {
        return new MessageDto.KeyboardButtonDto(
            id, label, kind, payload.isEmpty() ? null : payload, href
        );
    }
}