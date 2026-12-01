package com.enerjy.bankService.bank;

/** Статус черновика платежа (§4.3). */
public enum DraftStatus {
    DRAFT,
    AWAITING_CONFIRMATION,
    CONFIRMED,
    EXECUTING,
    EXECUTED,
    REJECTED_BY_USER,
    CANCELLED,
    EXPIRED
}
