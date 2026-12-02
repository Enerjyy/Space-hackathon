package com.enerjy.bankService.chat.service;

import com.enerjy.bankService.chat.domain.ButtonPress;
import com.enerjy.bankService.chat.domain.ChatMessage;
import com.enerjy.bankService.chat.dto.MessageDto;
import com.enerjy.bankService.chat.repo.ButtonPressRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class KeyboardService {
    private final ButtonPressRepository buttonPressRepository;
    private final ObjectMapper objectMapper;

    public boolean isButtonPressed(ChatMessage message, String buttonId) {
        return buttonPressRepository.existsByMessageIdAndButtonId(message, buttonId);
    }

    @Transactional
    public void markButtonPressed(ChatMessage message, String buttonId, String userId) {
        // Check if already pressed
        if (buttonPressRepository.existsByMessageIdAndButtonId(message, buttonId)) {
            throw new ButtonAlreadyPressedException("Button already pressed: " + buttonId);
        }

        // Save button press
        ButtonPress press = ButtonPress.builder()
                .message(message)
                .buttonId(buttonId)
                .payload(extractPayload(message, buttonId))
                .userId(userId)
                .build();
        buttonPressRepository.save(press);

        // Disable keyboard
        message.setKeyboardDisabled(true);
        message.setSelectedButtonId(buttonId);
    }

    public void validateCallbackButton(ChatMessage message, String payload, String buttonId, List<String> allowedHosts) {
        List<List<MessageDto.KeyboardButtonDto>> keyboard = parseKeyboard(message.getKeyboardJson());
        boolean found = keyboard.stream()
                .flatMap(List::stream)
                .anyMatch(btn -> "callback".equals(btn.kind()) 
                        && payload.equals(btn.payload()) 
                        && (buttonId == null || buttonId.equals(btn.id())));
        
        if (!found) {
            throw new ButtonNotFoundException("Callback button not found: " + payload);
        }
    }

    public void validateReplyButton(ChatMessage message, String label, String buttonId) {
        List<List<MessageDto.KeyboardButtonDto>> keyboard = parseKeyboard(message.getKeyboardJson());
        
        if (buttonId != null) {
            // Exact button match
            Optional<MessageDto.KeyboardButtonDto> btn = keyboard.stream()
                    .flatMap(List::stream)
                    .filter(b -> buttonId.equals(b.id()) && "reply".equals(b.kind()))
                    .findFirst();
            if (btn.isEmpty()) {
                throw new ButtonNotFoundException("Reply button not found: " + buttonId);
            }
            if (!label.equals(btn.get().label())) {
                throw new ButtonNotFoundException("Reply button label mismatch");
            }
        } else {
            // Find last reply button with this label
            Optional<MessageDto.KeyboardButtonDto> btn = keyboard.stream()
                    .flatMap(List::stream)
                    .filter(b -> "reply".equals(b.kind()) && label.equals(b.label()))
                    .reduce((first, second) -> second); // Get last one
            if (btn.isEmpty()) {
                throw new ButtonNotFoundException("Reply button not found with label: " + label);
            }
        }
    }

    public void validateLinkButton(String href, List<String> allowedHosts) {
        try {
            java.net.URI uri = new java.net.URI(href);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                throw new InvalidLinkException("Link must use HTTPS: " + href);
            }
            String host = uri.getHost();
            if (host == null || !allowedHosts.contains(host)) {
                throw new InvalidLinkException("Link host not allowed: " + host);
            }
        } catch (java.net.URISyntaxException e) {
            throw new InvalidLinkException("Invalid link URL: " + href);
        }
    }

    private String extractPayload(ChatMessage message, String buttonId) {
        List<List<MessageDto.KeyboardButtonDto>> keyboard = parseKeyboard(message.getKeyboardJson());
        return keyboard.stream()
                .flatMap(List::stream)
                .filter(btn -> buttonId.equals(btn.id()))
                .map(MessageDto.KeyboardButtonDto::payload)
                .findFirst()
                .orElse("");
    }

    private List<List<MessageDto.KeyboardButtonDto>> parseKeyboard(String keyboardJson) {
        if (keyboardJson == null || keyboardJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(keyboardJson, new TypeReference<List<List<MessageDto.KeyboardButtonDto>>>() {});
        } catch (Exception e) {
            log.warn("Failed to parse keyboard JSON", e);
            return List.of();
        }
    }

    public static class ButtonNotFoundException extends RuntimeException {
        public ButtonNotFoundException(String message) { super(message); }
    }

    public static class ButtonAlreadyPressedException extends RuntimeException {
        public ButtonAlreadyPressedException(String message) { super(message); }
    }

    public static class InvalidLinkException extends RuntimeException {
        public InvalidLinkException(String message) { super(message); }
    }
}