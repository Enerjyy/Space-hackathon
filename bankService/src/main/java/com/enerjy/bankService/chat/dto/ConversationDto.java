package com.enerjy.bankService.chat.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.enerjy.bankService.chat.domain.Role;

import java.time.Instant;
import java.util.UUID;

public record ConversationDto(
    UUID id,
    String title,
    Instant createdAt,
    Instant updatedAt
) {}