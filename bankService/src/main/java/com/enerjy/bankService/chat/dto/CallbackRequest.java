package com.enerjy.bankService.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record CallbackRequest(
    @NotNull UUID conversationId,
    @NotBlank String callback,
    UUID messageId,
    String buttonId
) {}