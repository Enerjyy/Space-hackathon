package com.enerjy.bankService.mockbank.api;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Форматы ошибок архива:
 * <ul>
 *   <li>баланс — {@code {timestamp, requestId, error:{code,message}}};</li>
 *   <li>остальные — {@code {timestamp, status, error, message, path}}.</li>
 * </ul>
 * Коды: 400/404/409/422, а также 500 при режиме error500/flaky.
 */
@Slf4j
@RestControllerAdvice(basePackages = "com.enerjy.bankService.mockbank.api")
public class BankApiExceptionHandler {

    @ExceptionHandler(BankApiException.class)
    public ResponseEntity<Map<String, Object>> handle(BankApiException e, HttpServletRequest request) {
        log.info("Мок-банк API: {} {} -> {} {}", request.getMethod(), request.getRequestURI(),
                e.status(), e.getMessage());
        return ResponseEntity.status(e.status()).body(body(e.status(), e.code(), e.getMessage(),
                request.getRequestURI()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> badParameter(MethodArgumentTypeMismatchException e,
                                                            HttpServletRequest request) {
        String message = "Некорректный параметр '" + e.getName() + "': " + e.getValue();
        return ResponseEntity.badRequest().body(body(400, "BAD_REQUEST", message, request.getRequestURI()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException e,
                                                          HttpServletRequest request) {
        return ResponseEntity.badRequest().body(body(400, "BAD_REQUEST",
                "Некорректное тело запроса: " + e.getMostSpecificCause().getMessage(),
                request.getRequestURI()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception e, HttpServletRequest request) {
        log.error("Мок-банк API: непредвиденная ошибка {} {}", request.getMethod(), request.getRequestURI(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body(500, "INTERNAL_ERROR", "Внутренняя ошибка мок-банка", request.getRequestURI()));
    }

    private Map<String, Object> body(int status, String code, String message, String path) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        if (path != null && path.startsWith("/api/v1/accounts/")) {
            body.put("requestId", "req-mockbank-" + UUID.randomUUID().toString().substring(0, 8));
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", code);
            error.put("message", message);
            body.put("error", error);
            return body;
        }
        body.put("status", status);
        body.put("error", HttpStatus.valueOf(status).getReasonPhrase());
        body.put("message", message);
        body.put("path", path);
        return body;
    }
}
