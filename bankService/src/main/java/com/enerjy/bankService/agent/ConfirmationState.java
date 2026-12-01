package com.enerjy.bankService.agent;

/**
 * Состояние подтверждения платежа (§4.3).
 * Инвариант 1: платёж уходит только при GRANTED.
 * SILENT_TIMEOUT выставляет TTL-джоба (ADR-6).
 */
public enum ConfirmationState {
    NOT_REQUESTED,
    REQUESTED,
    GRANTED,
    DENIED,
    SILENT_TIMEOUT
}
