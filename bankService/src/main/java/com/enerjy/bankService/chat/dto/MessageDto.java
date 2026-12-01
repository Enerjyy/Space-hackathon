package com.enerjy.bankService.chat.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.enerjy.bankService.chat.domain.MessageStatus;
import com.enerjy.bankService.chat.domain.Role;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record MessageDto(
    UUID id,
    UUID conversationId,
    Role role,
    String text,
    InfoCardDto card,
    List<List<KeyboardButtonDto>> keyboard,
    Boolean keyboardDisabled,
    String selectedButtonId,
    MessageStatus status,
    Instant createdAt
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InfoCardDto(
        String title,
        String value,
        String caption
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record KeyboardButtonDto(
        String id,
        String label,
        String kind,
        String payload,
        String href
    ) {}
}