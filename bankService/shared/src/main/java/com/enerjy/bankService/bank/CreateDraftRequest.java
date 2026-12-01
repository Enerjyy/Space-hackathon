package com.enerjy.bankService.bank;

/**
 * Запрос на создание черновика платежа (§4.2, contracts/payments/draft.create/request.json).
 */
public record CreateDraftRequest(
        String accountId,
        long amountMinor,
        String currency,
        String recipientUnp,
        String recipientName,
        String purpose
) {
}
