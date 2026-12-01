package com.enerjy.bankService.mockbank;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Админ-API мок-банка (MOCK_BANK_PLAN §6): переключение режима/latency и сброс
 * состояния БЕЗ рестарта. Только для демо.
 *
 * POST /admin/mode    {"mode":"error500"} | {"mode":"happy","operation":"draft-confirm"}
 * POST /admin/latency {"minMs":500,"maxMs":2000}
 * POST /admin/reset   сброс mb_drafts/mb_payments (транзакции не трогаем)
 * GET  /admin/mode    текущее состояние
 */
@Slf4j
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {

    private final MockBankProperties properties;
    private final MockModeService modeService;
    private final DraftRepository drafts;
    private final PaymentRepository payments;

    public record ModeRequest(String mode, String operation) {
    }

    public record LatencyRequest(long minMs, long maxMs) {
    }

    @GetMapping("/mode")
    public Map<String, Object> current() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", properties.getMode().name());
        out.put("operations", new LinkedHashMap<>(properties.getOperations()));
        out.put("latency", Map.of("minMs", properties.getLatency().getMinMs(),
                "maxMs", properties.getLatency().getMaxMs()));
        return out;
    }

    @PostMapping("/mode")
    public Map<String, Object> setMode(@RequestBody ModeRequest request) {
        if (request.mode() == null) {
            return Map.of("ok", false, "error", "mode обязателен");
        }
        MockBankProperties.Mode mode;
        try {
            mode = MockBankProperties.Mode.valueOf(request.mode().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Map.of("ok", false, "error", "неизвестный режим: " + request.mode());
        }
        if (request.operation() != null && !request.operation().isBlank()) {
            properties.getOperations().put(request.operation().trim(), mode);
            log.info("Админ: mockbank.operations.{} = {}", request.operation(), mode);
        } else {
            properties.setMode(mode);
            log.info("Админ: mockbank.mode = {}", mode);
        }
        return current();
    }

    @PostMapping("/latency")
    public Map<String, Object> setLatency(@RequestBody LatencyRequest request) {
        properties.getLatency().setMinMs(Math.max(0, request.minMs()));
        properties.getLatency().setMaxMs(Math.max(0, request.maxMs()));
        log.info("Админ: mockbank.latency = [{}..{}] ms", request.minMs(), request.maxMs());
        return current();
    }

    @PostMapping("/reset")
    public Map<String, Object> reset() {
        payments.deleteAll();
        drafts.deleteAll();
        modeService.resetFlaky();
        log.info("Админ: состояние мок-банка сброшено (mb_drafts/mb_payments/flaky)");
        return Map.of("ok", true);
    }
}