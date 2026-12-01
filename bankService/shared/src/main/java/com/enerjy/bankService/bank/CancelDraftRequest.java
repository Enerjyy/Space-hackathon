package com.enerjy.bankService.bank;

/** Запрос на отмену черновика платежа (contracts/payments/draft.cancel/request.json). */
public record CancelDraftRequest(String draftId, String reason) {
}
