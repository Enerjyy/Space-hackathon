package com.enerjy.bankService.agent;

/** Состояния автомата диалога (§4.3). Переходами управляет код оркестратора. */
public enum SessionState {
    IDLE,
    AWAITING_INTENT,
    SEARCH_PRESENTED,
    AWAITING_PAYMENT_DETAILS,
    DRAFT_CREATED,
    AWAITING_CONFIRMATION,
    AWAITING_CLARIFICATION,
    EXECUTED,
    EXPIRED,
    CANCELLED
}
