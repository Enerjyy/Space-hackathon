package com.enerjy.bankService.bank;

/** Статус ошибки «банка» (§4.2). */
public record ErrorDto(
        ErrorCode errorCode,
        int httpStatus,
        String message,
        boolean retryable,
        String traceId
) {
}
