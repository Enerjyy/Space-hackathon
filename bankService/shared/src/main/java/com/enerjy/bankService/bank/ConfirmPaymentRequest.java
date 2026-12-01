package com.enerjy.bankService.bank;

import java.util.UUID;

/**
 * Запрос на исполнение платежа (§4.2).
 * confirmationId — id строки payment_confirmation со state=GRANTED:
 * инвариант 1 (платёж уходит только после явного «да»).
 */
public record ConfirmPaymentRequest(String draftId, UUID confirmationId) {
}
