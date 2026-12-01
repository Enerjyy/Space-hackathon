package com.enerjy.bankService.chat.api;

import com.enerjy.bankService.chat.dto.ConversationDto;
import com.enerjy.bankService.chat.dto.ConversationListDto;
import com.enerjy.bankService.chat.dto.CreateConversationRequest;
import com.enerjy.bankService.chat.dto.ErrorResponse;
import com.enerjy.bankService.chat.service.ChatService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/chat/conversations")
@RequiredArgsConstructor
public class ConversationController {
    private final ChatService chatService;

    @PostMapping
    public ResponseEntity<ConversationDto> createConversation(
            @Valid @RequestBody(required = false) CreateConversationRequest request,
            HttpServletRequest httpRequest) {
        String userId = getUserId(httpRequest);
        ConversationDto conversation = chatService.createConversation(request, userId);
        return ResponseEntity.status(HttpStatus.CREATED).body(conversation);
    }

    @GetMapping
    public ResponseEntity<List<ConversationListDto>> getConversations(
            @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest httpRequest) {
        String userId = getUserId(httpRequest);
        limit = Math.min(Math.max(limit, 1), 100);
        List<ConversationListDto> conversations = chatService.getConversations(userId, limit);
        return ResponseEntity.ok(conversations);
    }

    @GetMapping("/{id}/messages")
    public ResponseEntity<?> getMessages(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before,
            HttpServletRequest httpRequest) {
        String userId = getUserId(httpRequest);
        
        var conversationOpt = chatService.findConversation(id, userId);
        if (conversationOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ErrorResponse.of("CONVERSATION_NOT_FOUND", "Conversation not found"));
        }
        
        limit = Math.min(Math.max(limit, 1), 100);
        java.time.Instant beforeInstant = before != null ? java.time.Instant.parse(before) : null;
        
        return ResponseEntity.ok(chatService.getMessages(id, limit, beforeInstant));
    }

    private String getUserId(HttpServletRequest request) {
        String userId = request.getHeader("X-User-Id");
        return userId != null && !userId.isBlank() ? userId : "demo-user";
    }
}