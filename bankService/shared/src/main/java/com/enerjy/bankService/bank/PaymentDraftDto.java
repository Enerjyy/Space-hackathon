package com.enerjy.bankService.bank;

import java.time.Instant;
import java.util.UUID;

/** Черновик платежа (§4.2). Подтверждение живёт отдельно (payment_confirmation). */
public record PaymentDraftDto(
        String draftId,
        String accountId,
        long amountMinor,
        String currency,
        String recipientUnp,
        String recipientName,
        String purpose,
        DraftStatus status,
        Instant createdAt,
        Instant expiresAt,
        UUID idempotencyKey
) {
}
