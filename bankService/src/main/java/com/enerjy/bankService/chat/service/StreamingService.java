package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.config.ChatProperties;
import com.enerjy.bankService.chat.domain.ChatMessage;
import com.enerjy.bankService.chat.domain.Conversation;
import com.enerjy.bankService.chat.domain.MessageStatus;
import com.enerjy.bankService.chat.dto.MessageDto;
import com.enerjy.bankService.chat.repo.ChatMessageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@RequiredArgsConstructor
@Slf4j
public class StreamingService {
    private final ChatMessageRepository messageRepository;
    private final AssistantEngine assistantEngine;
    private final MaskingService maskingService;
    private final KeyboardService keyboardService;
    private final ChatProperties chatProperties;
    private final ObjectMapper objectMapper;

    @Autowired
    @Qualifier("chatStreamExecutor")
    private ThreadPoolTaskExecutor streamExecutor;

    public SseEmitter streamResponse(Conversation conversation, ChatMessage userMessage, String userId) {
        return streamInternalCommon(conversation, userMessage, userId, null, null, null);
    }

    public SseEmitter streamCallbackResponse(Conversation conversation, ChatMessage userMessage, String userId,
                                              String callbackPayload, UUID messageId, String buttonId) {
        return streamInternalCommon(conversation, userMessage, userId, callbackPayload, messageId, buttonId);
    }

    private SseEmitter streamInternalCommon(Conversation conversation, ChatMessage userMessage, String userId,
                                             String callbackPayload, UUID messageId, String buttonId) {
        SseEmitter emitter = new SseEmitter((long) chatProperties.getStreamTimeoutMs());
        AtomicBoolean completed = new AtomicBoolean(false);
        
        // Create assistant message placeholder
        ChatMessage assistantMessage = ChatMessage.builder()
                .conversation(conversation)
                .role(com.enerjy.bankService.chat.domain.Role.ASSISTANT)
                .status(MessageStatus.STREAMING)
                .createdAt(Instant.now())
                .build();
        assistantMessage = messageRepository.save(assistantMessage);
        final ChatMessage assistantMessageRef = assistantMessage;
        
        // Update conversation timestamp
        conversation.setUpdatedAt(Instant.now());
        
        CompletableFuture.runAsync(() -> {
            try {
                streamInternal(emitter, completed, conversation, userMessage, assistantMessageRef, userId, callbackPayload, messageId, buttonId);
            } catch (Exception e) {
                log.error("Stream error for conversation {}", conversation.getId(), e);
                try {
                    // Пользователю — понятная причина без сырых HTTP-кодов и
                    // служебных сообщений; полная причина — в логе выше.
                    emitter.send(SseEmitter.event()
                            .name("error")
                            .data(objectMapper.writeValueAsString(
                                    new ErrorEvent("STREAM_ERROR",
                                            "Проблема на стороне сервера — повторите запрос. "
                                                    + "Если повторится, сообщите: сбой зафиксирован в журнале.",
                                            true))));
                } catch (IOException ignored) {}
                emitter.completeWithError(e);
            }
        }, streamExecutor);
        
        emitter.onCompletion(() -> {
            completed.set(true);
            log.debug("SSE completed for conversation {}", conversation.getId());
        });
        emitter.onTimeout(() -> {
            completed.set(true);
            log.warn("SSE timeout for conversation {}", conversation.getId());
            handleTimeout(assistantMessageRef);
            emitter.complete();
        });
        emitter.onError((ex) -> {
            completed.set(true);
            log.warn("SSE error for conversation {}: {}", conversation.getId(), ex.getMessage());
            handleClientDisconnect(assistantMessageRef);
        });
        
        return emitter;
    }

    private void streamInternal(SseEmitter emitter, AtomicBoolean completed, Conversation conversation,
                                ChatMessage userMessage, ChatMessage assistantMessage, String userId,
                                String callbackPayload, UUID messageId, String buttonId) throws IOException {
        // Send start event
        MessageDto userDto = toDto(userMessage);
        MessageDto assistantDto = toDto(assistantMessage);
        
        StartEvent startEvent = new StartEvent(conversation.getId(), assistantMessage.getId(), userDto);
        emitter.send(SseEmitter.event().name("start").data(objectMapper.writeValueAsString(startEvent)));
        
        // Get assistant reply
        AssistantEngine.ConversationContext ctx = new AssistantEngine.ConversationContext(
                getHistory(conversation.getId()),
                userMessage.getText(),
                callbackPayload,
                userId
        );
        AssistantEngine.AssistantReply reply = assistantEngine.reply(ctx);
        
        // Apply masking to text and card
        String maskedText = maskingService.maskCardNumbers(reply.text());
        MessageDto.InfoCardDto maskedCard = reply.card() != null ? 
                new MessageDto.InfoCardDto(
                        maskingService.maskCardNumbers(reply.card().title()),
                        maskingService.maskCardNumbers(reply.card().value()),
                        reply.card().caption() != null ? maskingService.maskCardNumbers(reply.card().caption()) : null
                ) : null;
        
        // Stream text by words
        String[] words = maskedText.split("(\\s+)");
        StringBuilder accumulatedText = new StringBuilder();
        
        for (int i = 0; i < words.length; i++) {
            if (completed.get()) return; // Client disconnected
            
            accumulatedText.append(words[i]);
            if (i < words.length - 1) {
                accumulatedText.append(" ");
            }
            
            DeltaEvent deltaEvent = new DeltaEvent(assistantMessage.getId(), words[i] + (i < words.length - 1 ? " " : ""));
            emitter.send(SseEmitter.event().name("delta").data(objectMapper.writeValueAsString(deltaEvent)));
            
            // Delay between words
            if (chatProperties.getStreamDelayMs() > 0) {
                try { Thread.sleep(chatProperties.getStreamDelayMs()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
        }
        
        // Update assistant message with full text
        assistantMessage.setText(maskedText);
        assistantMessage.setCardJson(maskedCard != null ? toJson(maskedCard) : null);
        assistantMessage.setKeyboardJson(reply.keyboard() != null ? toJson(reply.keyboard()) : null);
        
        // Send card if present
        if (maskedCard != null) {
            CardEvent cardEvent = new CardEvent(assistantMessage.getId(), maskedCard);
            emitter.send(SseEmitter.event().name("card").data(objectMapper.writeValueAsString(cardEvent)));
        }
        
        // Send keyboard if present
        if (reply.keyboard() != null && !reply.keyboard().isEmpty()) {
            KeyboardEvent keyboardEvent = new KeyboardEvent(assistantMessage.getId(), reply.keyboard());
            emitter.send(SseEmitter.event().name("keyboard").data(objectMapper.writeValueAsString(keyboardEvent)));
        }
        
        // Send done event
        assistantMessage.setStatus(MessageStatus.DONE);
        messageRepository.save(assistantMessage);
        
        DoneEvent doneEvent = new DoneEvent(assistantMessage.getId(), "done", assistantMessage.getCreatedAt());
        emitter.send(SseEmitter.event().name("done").data(objectMapper.writeValueAsString(doneEvent)));
        emitter.complete();
        
        // Send periodic ping comments during long streams (handled by the loop above with delays)
    }

    private void handleTimeout(ChatMessage assistantMessage) {
        assistantMessage.setStatus(MessageStatus.ERROR);
        assistantMessage.setErrorCode("TIMEOUT");
        messageRepository.save(assistantMessage);
    }

    private void handleClientDisconnect(ChatMessage assistantMessage) {
        if (assistantMessage.getStatus() == MessageStatus.STREAMING) {
            assistantMessage.setStatus(MessageStatus.ERROR);
            assistantMessage.setErrorCode("CANCELLED");
            messageRepository.save(assistantMessage);
        }
    }

    private List<MessageDto> getHistory(UUID conversationId) {
        return messageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId).stream()
                .map(this::toDto)
                .toList();
    }

    private MessageDto toDto(ChatMessage msg) {
        MessageDto.InfoCardDto card = null;
        if (msg.getCardJson() != null) {
            try {
                card = objectMapper.readValue(msg.getCardJson(), MessageDto.InfoCardDto.class);
            } catch (Exception ignored) {}
        }
        
        List<List<MessageDto.KeyboardButtonDto>> keyboard = null;
        if (msg.getKeyboardJson() != null) {
            try {
                keyboard = objectMapper.readValue(msg.getKeyboardJson(), 
                    objectMapper.getTypeFactory().constructCollectionType(List.class, 
                        objectMapper.getTypeFactory().constructCollectionType(List.class, MessageDto.KeyboardButtonDto.class)));
            } catch (Exception ignored) {}
        }
        
        return new MessageDto(
                msg.getId(),
                msg.getConversation().getId(),
                msg.getRole(),
                msg.getText(),
                card,
                keyboard,
                msg.isKeyboardDisabled(),
                msg.getSelectedButtonId(),
                msg.getStatus(),
                msg.getCreatedAt()
        );
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }

    // Event DTOs
    public record StartEvent(UUID conversationId, UUID assistantMessageId, MessageDto userMessage) {}
    public record DeltaEvent(UUID messageId, String text) {}
    public record CardEvent(UUID messageId, MessageDto.InfoCardDto card) {}
    public record KeyboardEvent(UUID messageId, List<List<MessageDto.KeyboardButtonDto>> keyboard) {}
    public record DoneEvent(UUID messageId, String status, Instant createdAt) {}
    public record ErrorEvent(String code, String message, boolean retryable) {}
}