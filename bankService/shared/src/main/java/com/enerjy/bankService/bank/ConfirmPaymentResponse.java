package com.enerjy.bankService.bank;

/** Результат подтверждения платежа (§4.2). */
public record ConfirmPaymentResponse(String paymentId, PaymentStatus status) {

    public enum PaymentStatus { EXECUTED, REJECTED, PENDING }
}
