package com.enerjy.bankService.chat.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "web_button_press", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"message_id", "button_id"})
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ButtonPress {
    @Id
    @GeneratedValue
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "message_id", nullable = false)
    private ChatMessage message;

    @Column(name = "button_id")
    private String buttonId;

    private String payload;

    @Column(name = "user_id")
    private String userId;

    @CreationTimestamp
    private Instant createdAt;
}
