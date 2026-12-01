package com.enerjy.bankService.chat.repo;

import com.enerjy.bankService.chat.domain.ButtonPress;
import com.enerjy.bankService.chat.domain.ChatMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface ButtonPressRepository extends JpaRepository<ButtonPress, UUID> {
    Optional<ButtonPress> findByMessageIdAndButtonId(ChatMessage messageId, String buttonId);
    
    boolean existsByMessageIdAndButtonId(ChatMessage messageId, String buttonId);
}