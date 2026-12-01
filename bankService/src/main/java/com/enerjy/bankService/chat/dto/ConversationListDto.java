package com.enerjy.bankService.chat.dto;

import java.time.Instant;
import java.util.UUID;

public record ConversationListDto(
    UUID id,
    String title,
    Instant lastMessageAt,
    long messageCount
) {}