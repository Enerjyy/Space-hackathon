package com.enerjy.bankService.chat.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles({"test", "mock"})
class MaskingServiceTest {

    @Autowired
    private MaskingService maskingService;

    @Test
    void mask16DigitCard() {
        String text = "Номер карты 1234567890123456 для оплаты";
        String masked = maskingService.maskCardNumbers(text);
        assertEquals("Номер карты •••• 3456 для оплаты", masked);
    }

    @Test
    void maskMultipleCards() {
        String text = "Карты: 1111222233334444 и 5555666677778888";
        String masked = maskingService.maskCardNumbers(text);
        assertEquals("Карты: •••• 4444 и •••• 8888", masked);
    }

    @Test
    void noMaskShortNumbers() {
        String text = "Телефон 12345678901"; // 11 digits - not masked
        String masked = maskingService.maskCardNumbers(text);
        assertEquals(text, masked);
    }

    @Test
    void noMaskLongNumbers() {
        String text = "Счёт 123456789012345678901"; // 21 digits - not masked (12-19 range)
        String masked = maskingService.maskCardNumbers(text);
        assertEquals(text, masked);
    }

    @Test
    void mask12DigitCard() {
        String text = "Карта 123456789012"; // 12 digits - masked
        String masked = maskingService.maskCardNumbers(text);
        assertEquals("Карта •••• 9012", masked);
    }

    @Test
    void mask19DigitCard() {
        String text = "Карта 1234567890123456789"; // 19 digits - masked
        String masked = maskingService.maskCardNumbers(text);
        assertEquals("Карта •••• 6789", masked);
    }

    @Test
    void nullInput() {
        assertNull(maskingService.maskCardNumbers(null));
    }

    @Test
    void emptyInput() {
        assertEquals("", maskingService.maskCardNumbers(""));
    }
}