package com.enerjy.bankService.chat.api;

import com.enerjy.bankService.chat.config.ChatProperties;
import com.enerjy.bankService.chat.dto.CreateAssistantMessageRequest;
import com.enerjy.bankService.chat.dto.ErrorResponse;
import com.enerjy.bankService.chat.dto.MessageDto;
import com.enerjy.bankService.chat.service.ChatService;
import com.enerjy.bankService.chat.service.KeyboardService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/chat/conversations")
@RequiredArgsConstructor
@Slf4j
public class InternalMessageController {
    private final ChatService chatService;
    private final KeyboardService keyboardService;
    private final ChatProperties chatProperties;

    @Value("${chat.internal-token:}")
    private String internalToken;

    @PostMapping("/{id}/assistant-messages")
    public ResponseEntity<?> createAssistantMessage(
            @PathVariable UUID id,
            @Valid @RequestBody CreateAssistantMessageRequest request,
            HttpServletRequest httpRequest) {
        
        // Check internal token if configured
        if (internalToken != null && !internalToken.isBlank()) {
            String token = httpRequest.getHeader("X-Internal-Token");
            if (!internalToken.equals(token)) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(ErrorResponse.of("UNAUTHORIZED", "Invalid internal token"));
            }
        }

        // Internal-канал уже авторизован токеном и работает от имени системы,
        // поэтому диалог не фильтруется по пользователю.
        var conversationOpt = chatService.findConversation(id);
        if (conversationOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ErrorResponse.of("CONVERSATION_NOT_FOUND", "Conversation not found"));
        }
        var conversation = conversationOpt.get();

        // Validate text or card is present
        if ((request.text() == null || request.text().isBlank()) && request.card() == null) {
            return ResponseEntity.badRequest()
                    .body(ErrorResponse.of("VALIDATION_ERROR", "Either text or card is required"));
        }

        // Validate keyboard constraints
        if (request.keyboard() != null) {
            if (request.keyboard().size() > 6) {
                return ResponseEntity.badRequest()
                        .body(ErrorResponse.of("VALIDATION_ERROR", "Keyboard cannot have more than 6 rows"));
            }
            
            for (List<CreateAssistantMessageRequest.KeyboardButtonDto> row : request.keyboard()) {
                if (row.size() > 4) {
                    return ResponseEntity.badRequest()
                            .body(ErrorResponse.of("VALIDATION_ERROR", "Keyboard row cannot have more than 4 buttons"));
                }
                
                for (CreateAssistantMessageRequest.KeyboardButtonDto btn : row) {
                    if (btn.label().length() > 64) {
                        return ResponseEntity.badRequest()
                                .body(ErrorResponse.of("VALIDATION_ERROR", "Button label too long (max 64 chars)"));
                    }
                    if (btn.id().length() > 64) {
                        return ResponseEntity.badRequest()
                                .body(ErrorResponse.of("VALIDATION_ERROR", "Button id too long (max 64 chars)"));
                    }
                    if (btn.payload() != null && btn.payload().length() > 64) {
                        return ResponseEntity.badRequest()
                                .body(ErrorResponse.of("VALIDATION_ERROR", "Button payload too long (max 64 chars)"));
                    }
                    if (btn.href() != null && btn.href().length() > 2048) {
                        return ResponseEntity.badRequest()
                                .body(ErrorResponse.of("VALIDATION_ERROR", "Button href too long (max 2048 chars)"));
                    }
                    
                    // Validate link button
                    if ("link".equals(btn.kind())) {
                        if (btn.href() == null || btn.href().isBlank()) {
                            return ResponseEntity.badRequest()
                                    .body(ErrorResponse.of("VALIDATION_ERROR", "Link button requires href"));
                        }
                        try {
                            keyboardService.validateLinkButton(btn.href(), chatProperties.getAllowedLinkHosts());
                        } catch (KeyboardService.InvalidLinkException e) {
                            return ResponseEntity.badRequest()
                                    .body(ErrorResponse.of("VALIDATION_ERROR", e.getMessage()));
                        }
                    }
                }
            }
        }

        // Convert DTOs
        MessageDto.InfoCardDto card = request.card() != null ? 
                new MessageDto.InfoCardDto(request.card().title(), request.card().value(), request.card().caption()) : null;
        
        List<List<MessageDto.KeyboardButtonDto>> keyboard = request.keyboard() != null ?
                request.keyboard().stream()
                        .map(row -> row.stream()
                                .map(btn -> new MessageDto.KeyboardButtonDto(
                                        btn.id(), btn.label(), btn.kind(), btn.payload(), btn.href()))
                                .toList())
                        .toList() : null;

        var message = chatService.createAssistantMessage(conversation, request.text(), card, keyboard, "internal");
        
        return ResponseEntity.status(HttpStatus.CREATED).body(toFullDto(message));
    }

    private MessageDto toFullDto(com.enerjy.bankService.chat.domain.ChatMessage msg) {
        MessageDto.InfoCardDto card = null;
        if (msg.getCardJson() != null) {
            try {
                card = new com.fasterxml.jackson.databind.ObjectMapper().readValue(msg.getCardJson(), MessageDto.InfoCardDto.class);
            } catch (Exception ignored) {}
        }
        
        List<List<MessageDto.KeyboardButtonDto>> keyboard = null;
        if (msg.getKeyboardJson() != null) {
            try {
                keyboard = new com.fasterxml.jackson.databind.ObjectMapper().readValue(msg.getKeyboardJson(), 
                    new com.fasterxml.jackson.core.type.TypeReference<List<List<MessageDto.KeyboardButtonDto>>>() {});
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
}