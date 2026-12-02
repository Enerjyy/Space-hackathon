package com.enerjy.bankService.chat.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "web_chat_message")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ChatMessage {
    @Id
    @GeneratedValue
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "conversation_id", nullable = false)
    private Conversation conversation;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private Role role;

    @Column(columnDefinition = "TEXT")
    private String text;

    @Column(name = "card_json", columnDefinition = "TEXT")
    private String cardJson;

    @Column(name = "keyboard_json", columnDefinition = "TEXT")
    private String keyboardJson;

    @Column(name = "keyboard_disabled")
    private boolean keyboardDisabled = false;

    @Column(name = "selected_button_id")
    private String selectedButtonId;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private MessageStatus status;

    @Column(name = "error_code")
    private String errorCode;

    @CreationTimestamp
    private Instant createdAt;
}
