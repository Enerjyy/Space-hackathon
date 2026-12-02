package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.domain.ChatMessage;
import com.enerjy.bankService.chat.domain.Conversation;
import com.enerjy.bankService.chat.domain.MessageStatus;
import com.enerjy.bankService.chat.domain.Role;
import com.enerjy.bankService.chat.dto.ConversationDto;
import com.enerjy.bankService.chat.dto.ConversationListDto;
import com.enerjy.bankService.chat.dto.CreateConversationRequest;
import com.enerjy.bankService.chat.dto.MessageDto;
import com.enerjy.bankService.chat.repo.ConversationRepository;
import com.enerjy.bankService.chat.repo.ChatMessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class ChatService {
    private final ConversationRepository conversationRepository;
    private final ChatMessageRepository messageRepository;

    @Transactional
    public ConversationDto createConversation(CreateConversationRequest request, String userId) {
        String title = (request.title() != null && !request.title().isBlank()) ? request.title() : "Новый диалог";
        
        Conversation conversation = Conversation.builder()
                .title(title)
                .userId(userId)
                .build();
        
        conversation = conversationRepository.save(conversation);
        
        log.info("Created conversation {} for user {}", conversation.getId(), userId);
        return toConversationDto(conversation);
    }

    @Transactional(readOnly = true)
    public List<ConversationListDto> getConversations(String userId, int limit) {
        List<Conversation> conversations = conversationRepository.findAllByUserIdOrderByUpdatedAtDesc(userId, PageRequest.of(0, limit));
        
        return conversations.stream().map(this::toListDto).toList();
    }

    @Transactional(readOnly = true)
    public Optional<Conversation> findConversation(UUID id, String userId) {
        return conversationRepository.findByIdAndUserId(id, userId);
    }

    /** Поиск без привязки к пользователю — только для доверенного internal-канала. */
    public Optional<Conversation> findConversation(UUID id) {
        return conversationRepository.findById(id);
    }

    @Transactional
    public ChatMessage createUserMessage(Conversation conversation, String text, String userId) {
        ChatMessage message = ChatMessage.builder()
                .conversation(conversation)
                .role(Role.USER)
                .text(text)
                .status(MessageStatus.DONE)
                .createdAt(Instant.now())
                .build();
        
        message = messageRepository.save(message);
        
        // Update conversation timestamp
        conversation.setUpdatedAt(Instant.now());
        conversationRepository.save(conversation);
        
        log.debug("Created user message {} in conversation {}", message.getId(), conversation.getId());
        return message;
    }

    @Transactional
    public ChatMessage createAssistantMessage(Conversation conversation, String text, 
                                              MessageDto.InfoCardDto card, 
                                              List<List<MessageDto.KeyboardButtonDto>> keyboard,
                                              String userId) {
        ChatMessage message = ChatMessage.builder()
                .conversation(conversation)
                .role(Role.ASSISTANT)
                .text(text)
                .cardJson(card != null ? toJson(card) : null)
                .keyboardJson(keyboard != null ? toJson(keyboard) : null)
                .status(MessageStatus.DONE)
                .createdAt(Instant.now())
                .build();
        
        message = messageRepository.save(message);
        
        conversation.setUpdatedAt(Instant.now());
        conversationRepository.save(conversation);
        
        log.debug("Created assistant message {} in conversation {}", message.getId(), conversation.getId());
        return message;
    }

    @Transactional(readOnly = true)
    public List<MessageDto> getMessages(UUID conversationId, int limit, Instant before) {
        List<ChatMessage> messages;
        if (before != null) {
            messages = messageRepository.findByConversationIdAndCreatedAtBeforeOrderByCreatedAtAsc(conversationId, before);
        } else {
            messages = messageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);
        }
        
        // Apply limit (get last N messages)
        if (messages.size() > limit) {
            messages = messages.subList(messages.size() - limit, messages.size());
        }
        
        return messages.stream().map(this::toDto).toList();
    }

    @Transactional
    public void updateMessageStatus(ChatMessage message, MessageStatus status, String errorCode) {
        message.setStatus(status);
        if (errorCode != null) {
            message.setErrorCode(errorCode);
        }
        messageRepository.save(message);
    }

    private ConversationDto toConversationDto(Conversation c) {
        return new ConversationDto(c.getId(), c.getTitle(), c.getCreatedAt(), c.getUpdatedAt());
    }

    private ConversationListDto toListDto(Conversation c) {
        long count = messageRepository.countByConversationId(c.getId());
        Instant lastMsg = messageRepository.findTopByConversationIdOrderByCreatedAtDesc(c.getId())
                .map(ChatMessage::getCreatedAt).orElse(c.getCreatedAt());
        return new ConversationListDto(c.getId(), c.getTitle(), lastMsg, count);
    }

    private MessageDto toDto(ChatMessage msg) {
        MessageDto.InfoCardDto card = null;
        if (msg.getCardJson() != null) {
            // Will be parsed by caller with ObjectMapper
        }
        
        return new MessageDto(
                msg.getId(),
                msg.getConversation().getId(),
                msg.getRole(),
                msg.getText(),
                null, // card - will be set by caller if needed
                null, // keyboard - will be set by caller if needed
                msg.isKeyboardDisabled(),
                msg.getSelectedButtonId(),
                msg.getStatus(),
                msg.getCreatedAt()
        );
    }

    private String toJson(Object obj) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }
}