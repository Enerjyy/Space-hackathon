package com.enerjy.bankService.chat.api;

import com.enerjy.bankService.chat.config.ChatProperties;
import com.enerjy.bankService.chat.domain.ChatMessage;
import com.enerjy.bankService.chat.domain.Conversation;
import com.enerjy.bankService.chat.dto.CallbackRequest;
import com.enerjy.bankService.chat.dto.ErrorResponse;
import com.enerjy.bankService.chat.dto.MessageDto;
import com.enerjy.bankService.chat.dto.SendMessageRequest;
import com.enerjy.bankService.chat.repo.ChatMessageRepository;
import com.enerjy.bankService.chat.service.ChatService;
import com.enerjy.bankService.chat.service.KeyboardService;
import com.enerjy.bankService.chat.service.RateLimiter;
import com.enerjy.bankService.chat.service.StreamingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
@Slf4j
public class ChatController {
    private final ChatService chatService;
    private final StreamingService streamingService;
    private final KeyboardService keyboardService;
    private final RateLimiter rateLimiter;
    private final ChatMessageRepository messageRepository;
    private final ChatProperties chatProperties;

    @PostMapping(value = "/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter sendMessage(
            @Valid @RequestBody SendMessageRequest request,
            HttpServletRequest httpRequest) {
        String userId = getUserId(httpRequest);
        UUID conversationId = request.conversationId();
        String text = request.text().trim();
        if (text.isEmpty()) {
            throw new InvalidMessageException("Message text must not be blank");
        }

        // Validate conversation
        var conversationOpt = chatService.findConversation(conversationId, userId);
        if (conversationOpt.isEmpty()) {
            throw new ConversationNotFoundException("Conversation not found: " + conversationId);
        }
        var conversation = conversationOpt.get();

        // Rate limit
        try {
            rateLimiter.checkLimit(conversationId.toString());
        } catch (RateLimiter.RateLimitedException e) {
            throw new RateLimitedException(e.getMessage());
        }

        // Check if this is a reply button press (text matches a reply button label)
        handleReplyButtonPress(conversation, text, userId);

        // Create user message
        var userMessage = chatService.createUserMessage(conversation, text, userId);

        // Stream assistant response
        return streamingService.streamResponse(conversation, userMessage, userId);
    }

    private void handleReplyButtonPress(Conversation conversation, String text, String userId) {
        // Find last assistant message with a reply button matching this text
        List<ChatMessage> messages = messageRepository.findByConversationIdOrderByCreatedAtAsc(conversation.getId());
        
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage msg = messages.get(i);
            if (msg.getRole() == com.enerjy.bankService.chat.domain.Role.ASSISTANT 
                    && msg.getKeyboardJson() != null
                    && !msg.isKeyboardDisabled()) {
                try {
                    keyboardService.validateReplyButton(msg, text, null);
                    // Found matching reply button - mark it pressed
                    List<List<MessageDto.KeyboardButtonDto>> keyboard = parseKeyboard(msg.getKeyboardJson());
                    Optional<String> pressedBtn = keyboard.stream()
                            .flatMap(List::stream)
                            .filter(btn -> "reply".equals(btn.kind()) && text.equals(btn.label()))
                            .map(MessageDto.KeyboardButtonDto::id)
                            .reduce((first, second) -> second); // Get last one
                    
                    if (pressedBtn.isPresent()) {
                        keyboardService.markButtonPressed(msg, pressedBtn.get(), userId);
                        messageRepository.save(msg);
                    }
                    break; // Only handle the most recent matching keyboard
                } catch (KeyboardService.ButtonNotFoundException ignored) {
                    // Not a reply button press, continue
                }
            }
        }
    }

    @PostMapping(value = "/messages/callback", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter sendCallback(
            @Valid @RequestBody CallbackRequest request,
            HttpServletRequest httpRequest) {
        String userId = getUserId(httpRequest);
        UUID conversationId = request.conversationId();
        String callback = request.callback();
        UUID messageId = request.messageId();
        String buttonId = request.buttonId();

        // Validate conversation
        var conversationOpt = chatService.findConversation(conversationId, userId);
        if (conversationOpt.isEmpty()) {
            throw new ConversationNotFoundException("Conversation not found: " + conversationId);
        }
        var conversation = conversationOpt.get();

        // Rate limit
        try {
            rateLimiter.checkLimit(conversationId.toString());
        } catch (RateLimiter.RateLimitedException e) {
            throw new RateLimitedException(e.getMessage());
        }

        // Validate callback button
        if (messageId != null && buttonId != null) {
            // Strict validation: specific message and button
            var messageOpt = messageRepository.findById(messageId);
            if (messageOpt.isEmpty() || !messageOpt.get().getConversation().getId().equals(conversationId)) {
                throw new ButtonNotFoundException("Button not found");
            }
            var message = messageOpt.get();
            try {
                keyboardService.validateCallbackButton(message, callback, buttonId, chatProperties.getAllowedLinkHosts());
                // Mark button as pressed
                keyboardService.markButtonPressed(message, buttonId, userId);
                messageRepository.save(message);
            } catch (KeyboardService.ButtonAlreadyPressedException e) {
                throw new ButtonAlreadyPressedException(e.getMessage());
            } catch (KeyboardService.ButtonNotFoundException e) {
                throw new ButtonNotFoundException(e.getMessage());
            }
        } else {
            // Find unused callback button with this payload in conversation
            List<ChatMessage> messages = messageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);
            ChatMessage targetMessage = null;
            String targetButtonId = null;
            boolean alreadyPressed = false;

            for (int i = messages.size() - 1; i >= 0; i--) {
                ChatMessage msg = messages.get(i);
                if (msg.getRole() == com.enerjy.bankService.chat.domain.Role.ASSISTANT 
                        && msg.getKeyboardJson() != null) {
                    try {
                        keyboardService.validateCallbackButton(msg, callback, null, chatProperties.getAllowedLinkHosts());
                        // Check if button already pressed
                        List<List<MessageDto.KeyboardButtonDto>> keyboard = parseKeyboard(msg.getKeyboardJson());
                        Optional<String> pressedBtn = keyboard.stream()
                                .flatMap(List::stream)
                                .filter(btn -> "callback".equals(btn.kind()) && callback.equals(btn.payload()))
                                .map(MessageDto.KeyboardButtonDto::id)
                                .findFirst();
                        if (pressedBtn.isPresent()) {
                            if (keyboardService.isButtonPressed(msg, pressedBtn.get())) {
                                alreadyPressed = true;
                                continue;
                            }
                            targetMessage = msg;
                            targetButtonId = pressedBtn.get();
                            break;
                        }
                    } catch (KeyboardService.ButtonNotFoundException ignored) {}
                }
            }

            if (targetMessage == null) {
                if (alreadyPressed) {
                    throw new ButtonAlreadyPressedException("Button already pressed: " + callback);
                }
                throw new ButtonNotFoundException("Callback button not found: " + callback);
            }
            
            // Mark button as pressed
            keyboardService.markButtonPressed(targetMessage, targetButtonId, userId);
            messageRepository.save(targetMessage);
        }

        // Create user message representing the callback
        var userMessage = chatService.createUserMessage(conversation, "[" + callback + "]", userId);

        return streamingService.streamCallbackResponse(conversation, userMessage, userId, callback, messageId, buttonId);
    }
    
    private List<List<MessageDto.KeyboardButtonDto>> parseKeyboard(String keyboardJson) {
        if (keyboardJson == null || keyboardJson.isBlank()) {
            return List.of();
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(keyboardJson, 
                new com.fasterxml.jackson.core.type.TypeReference<List<List<MessageDto.KeyboardButtonDto>>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String getUserId(HttpServletRequest request) {
        String userId = request.getHeader("X-User-Id");
        return userId != null && !userId.isBlank() ? userId : "demo-user";
    }

    public static class InvalidMessageException extends RuntimeException {
        public InvalidMessageException(String message) { super(message); }
    }

    public static class ConversationNotFoundException extends RuntimeException {
        public ConversationNotFoundException(String message) { super(message); }
    }

    public static class RateLimitedException extends RuntimeException {
        public RateLimitedException(String message) { super(message); }
    }

    public static class ButtonNotFoundException extends RuntimeException {
        public ButtonNotFoundException(String message) { super(message); }
    }

    public static class ButtonAlreadyPressedException extends RuntimeException {
        public ButtonAlreadyPressedException(String message) { super(message); }
    }
}