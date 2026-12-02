package com.enerjy.bankService.agent;

/**
 * Интенты (§4.3). Определяет NLU/Extractor (модель) или тесты (hard-coded).
 *
 * <p>Новый API архива (ADR-12): BALANCE, LIST_COUNTERPARTIES, LIST_DOCUMENTS,
 * DOCUMENT_STATUS, CREATE_DOCUMENT. Старые SEARCH_TXNS/CREATE_PAYMENT/FORECAST
 * сохранены для регрессии. Нечёткий поиск по неполному запросу — FIND_ANYTHING
 * (ADR-17): только поиск, read-only, ничего не создаёт и не подписывает.</p>
 */
public enum Intent {
    SEARCH_TXNS,
    FIND_ANYTHING,
    CREATE_PAYMENT,
    CONFIRM_PAYMENT,
    CANCEL_PAYMENT,
    FORECAST,
    BALANCE,
    LIST_COUNTERPARTIES,
    LIST_DOCUMENTS,
    DOCUMENT_STATUS,
    CREATE_DOCUMENT,
    EXPLAIN,
    SMALL_TALK,
    OUT_OF_SCOPE,
    AMBIGUOUS
}
