package com.enerjy.bankService.chat.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record CreateAssistantMessageRequest(
    @NotNull String text,
    InfoCardDto card,
    @Size(max = 6) List<List<KeyboardButtonDto>> keyboard
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InfoCardDto(
        String title,
        String value,
        String caption
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record KeyboardButtonDto(
        @NotBlank String id,
        @NotBlank @Size(max = 64) String label,
        @NotBlank String kind,
        @Size(max = 64) String payload,
        @Size(max = 2048) String href
    ) {}
}