package com.enerjy.bankService.chat.handler;

import com.enerjy.bankService.chat.ChatChannel;
import com.enerjy.bankService.chat.MessageListener;
import com.enerjy.bankService.chat.MessageSender;
import com.enerjy.bankService.chat.model.ChatMessage;
import com.enerjy.bankService.agent.AgentOrchestrator;
import com.enerjy.bankService.agent.AgentReply;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Движок чата (Wave 3): каждое сообщение канала прогоняет через
 * AgentOrchestrator.handleTextReply — там NLU (модель), автомат сессии,
 * вызовы «банка» и трейс. Ответ с кнопками (ADR-17) рендерит канал:
 * подписи кнопок уходят reply-клавиатурой, текст — сообщением (ADR-5).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentMessageHandler implements MessageListener {

    private final AgentOrchestrator orchestrator;

    @Override
    public void onMessage(ChatMessage message, MessageSender reply) {
        log.info("Входящее сообщение [chatId={}, sender={}]: {}",
                message.chatId(), message.senderName(), message.text());
        String text = message.text() == null ? "" : message.text().trim();
        if (text.startsWith("/start")) {
            reply.send(message.chatId(),
                    "Здравствуйте! Я банковский ассистент для ИП: поиск транзакций, "
                            + "подготовка платежа с явным подтверждением, прогноз денежного потока "
                            + "и объяснение моих решений («почему ты так решил?»). Чем помочь?");
            return;
        }
        if (text.isEmpty()) {
            return;
        }
        String channel = reply instanceof ChatChannel chatChannel ? chatChannel.name() : "web";
        try {
            AgentReply answer = orchestrator.handleTextReply(channel, message.chatId(), text);
            List<String> labels = answer.buttons().stream().map(AgentReply.Button::label).toList();
            reply.send(message.chatId(), answer.text(), labels);
        } catch (Exception e) {
            log.error("Сбой обработки сообщения", e);
            reply.send(message.chatId(), "Внутренняя ошибка агента, попробуйте ещё раз.");
        }
    }
}
