package com.enerjy.bankService.chat.repo;

import com.enerjy.bankService.chat.domain.ChatMessage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ChatMessageRepository extends JpaRepository<ChatMessage, UUID> {
    List<ChatMessage> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);
    
    Page<ChatMessage> findByConversationIdOrderByCreatedAtAsc(UUID conversationId, Pageable pageable);
    
    List<ChatMessage> findByConversationIdAndCreatedAtBeforeOrderByCreatedAtAsc(UUID conversationId, Instant before);
    
    long countByConversationId(UUID conversationId);
    
    Optional<ChatMessage> findTopByConversationIdOrderByCreatedAtDesc(UUID conversationId);
}