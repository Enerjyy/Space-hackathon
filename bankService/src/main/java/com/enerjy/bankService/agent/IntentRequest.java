package com.enerjy.bankService.agent;

import java.util.Map;

/**
 * Результат NLU/Extractor (§4.2): свободный текст -> intent + слоты + confidence.
 * Низкая confidence -> AMBIGUOUS, оркестратор задаёт уточняющий вопрос (код).
 */
public record IntentRequest(
        Intent intent,
        Map<String, String> slots,
        double confidence,
        String rawText
) {
}
