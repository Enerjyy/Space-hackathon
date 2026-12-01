package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.dto.MessageDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Placeholder for OpenAI integration.
 * Enabled when AI_API_KEY and AI_BASE_URL are configured.
 * Currently returns fallback response without calling external API.
 */
@Component
public class OpenAiAssistantEngine implements AssistantEngine {
    private final String apiKey;
    private final String baseUrl;

    public OpenAiAssistantEngine(
            @Value("${AI_API_KEY:}") String apiKey,
            @Value("${AI_BASE_URL:}") String baseUrl) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
    }

    @Override
    public AssistantReply reply(ConversationContext ctx) {
        // TODO: Implement real OpenAI call when API key is provided
        // For now, return a simple fallback
        return new AssistantReply(
            "ИИ-ассистент временно недоступен. Используется демо-режим.",
            null,
            List.of(List.of(
                new MessageDto.KeyboardButtonDto("menu", "В меню", "callback", "menu", null)
            ))
        );
    }
}