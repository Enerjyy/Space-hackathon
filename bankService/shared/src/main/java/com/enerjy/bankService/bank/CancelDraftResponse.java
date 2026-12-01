package com.enerjy.bankService.bank;

/** Ответ на отмену черновика (contracts/payments/draft.cancel/response.ok.json). */
public record CancelDraftResponse(String draftId, DraftStatus status) {
}
