package com.enerjy.bankService.bank;

/**
 * Код ошибки мока/будущего реального API (§4.3).
 * CONFLICT добавлен в Wave 1: повторное подтверждение драфта
 * (см. contracts/payments/draft.confirm/response.conflict.json).
 */
public enum ErrorCode {
    UPSTREAM_500,
    TIMEOUT,
    EMPTY_RESULT,
    VALIDATION,
    AMBIGUOUS_QUERY,
    MISSING_CONFIRMATION,
    LIMIT_EXCEEDED,
    CONFLICT
}
