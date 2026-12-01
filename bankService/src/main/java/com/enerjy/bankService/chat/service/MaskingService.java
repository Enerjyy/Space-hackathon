package com.enerjy.bankService.chat.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@Slf4j
public class MaskingService {
    // Pattern for 12-19 digit card numbers
    private static final Pattern CARD_PATTERN = Pattern.compile("\\b(\\d{12,19})\\b");

    public String maskCardNumbers(String text) {
        if (text == null) return null;
        Matcher matcher = CARD_PATTERN.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String card = matcher.group(1);
            String masked = "•••• " + card.substring(card.length() - 4);
            matcher.appendReplacement(sb, masked);
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}