package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.domain.ChatMessage;
import com.enerjy.bankService.chat.domain.Conversation;
import com.enerjy.bankService.chat.domain.Role;
import com.enerjy.bankService.chat.dto.MessageDto;
import com.enerjy.bankService.chat.repo.ButtonPressRepository;
import com.enerjy.bankService.chat.repo.ChatMessageRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles({"test", "mock"})
@Transactional
class KeyboardServiceTest {

    @Autowired
    private KeyboardService keyboardService;

    @Autowired
    private ChatMessageRepository messageRepository;

    @Autowired
    private ButtonPressRepository buttonPressRepository;

    @Autowired
    private com.enerjy.bankService.chat.repo.ConversationRepository conversationRepository;

    @Test
    void disableKeyboardAfterPress() {
        // Create conversation
        Conversation conv = Conversation.builder()
                .title("Test")
                .userId("test-user")
                .build();
        conv = conversationRepository.save(conv);

        // Create assistant message with keyboard
        ChatMessage msg = ChatMessage.builder()
                .conversation(conv)
                .role(Role.ASSISTANT)
                .text("Test")
                .keyboardJson("[[{\"id\":\"btn1\",\"label\":\"Button 1\",\"kind\":\"callback\",\"payload\":\"test\"}]]")
                .status(com.enerjy.bankService.chat.domain.MessageStatus.DONE)
                .createdAt(Instant.now())
                .build();
        msg = messageRepository.save(msg);

        // Press button
        keyboardService.markButtonPressed(msg, "btn1", "user1");

        // Reload message
        ChatMessage reloaded = messageRepository.findById(msg.getId()).orElseThrow();
        assertTrue(reloaded.isKeyboardDisabled());
        assertEquals("btn1", reloaded.getSelectedButtonId());

        // Check button press recorded
        assertTrue(buttonPressRepository.existsByMessageAndButtonId(msg, "btn1"));
    }

    @Test
    void repeatPressThrowsConflict() {
        Conversation conv = Conversation.builder()
                .title("Test")
                .userId("test-user")
                .build();
        conv = conversationRepository.save(conv);

        ChatMessage msg = ChatMessage.builder()
                .conversation(conv)
                .role(Role.ASSISTANT)
                .text("Test")
                .keyboardJson("[[{\"id\":\"btn1\",\"label\":\"Button 1\",\"kind\":\"callback\",\"payload\":\"test\"}]]")
                .status(com.enerjy.bankService.chat.domain.MessageStatus.DONE)
                .createdAt(Instant.now())
                .build();
        ChatMessage saved = messageRepository.save(msg);
        final ChatMessage msgFinal = saved;

        keyboardService.markButtonPressed(msgFinal, "btn1", "user1");

        // Second press should throw
        assertThrows(KeyboardService.ButtonAlreadyPressedException.class, () -> 
            keyboardService.markButtonPressed(msgFinal, "btn1", "user1"));
    }

    @Test
    void linkButtonDoesNotBlockKeyboard() {
        Conversation conv = Conversation.builder()
                .title("Test")
                .userId("test-user")
                .build();
        conv = conversationRepository.save(conv);

        ChatMessage msg = ChatMessage.builder()
                .conversation(conv)
                .role(Role.ASSISTANT)
                .text("Test")
                .keyboardJson("[[{\"id\":\"link1\",\"label\":\"Link\",\"kind\":\"link\",\"href\":\"https://example.com\"}]]")
                .status(com.enerjy.bankService.chat.domain.MessageStatus.DONE)
                .createdAt(Instant.now())
                .build();
        msg = messageRepository.save(msg);

        // Link buttons don't call markButtonPressed, keyboard stays enabled
        assertFalse(msg.isKeyboardDisabled());
    }

    @Test
    void validateLinkButtonAllowlist() {
        // Valid host
        assertDoesNotThrow(() -> keyboardService.validateLinkButton("https://example.com/page", List.of("example.com")));
        
        // Invalid host
        assertThrows(KeyboardService.InvalidLinkException.class, () -> 
            keyboardService.validateLinkButton("https://evil.com/page", List.of("example.com")));
        
        // Non-HTTPS
        assertThrows(KeyboardService.InvalidLinkException.class, () -> 
            keyboardService.validateLinkButton("http://example.com/page", List.of("example.com")));
    }
}