package com.enerjy.bankService.agent;

/** Интенты (§4.3). Определяет NLU/Extractor (модель) или тесты (hard-coded, Wave 2). */
public enum Intent {
    SEARCH_TXNS,
    CREATE_PAYMENT,
    CONFIRM_PAYMENT,
    CANCEL_PAYMENT,
    FORECAST,
    EXPLAIN,
    SMALL_TALK,
    OUT_OF_SCOPE,
    AMBIGUOUS
}
