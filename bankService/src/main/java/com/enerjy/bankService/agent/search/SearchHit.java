package com.enerjy.bankService.agent.search;

import java.util.Map;

/**
 * Одна находка универсального поиска (ADR-17, Этап 2).
 *
 * @param entityType DOCUMENT/COUNTERPARTY/CLIENT/ACCOUNT (банковские) или
 *                   PAYMENT_DRAFT/DOCUMENT_DRAFT (локальные черновики)
 * @param id         идентификатор (documentId / counterpartyId / clientId /
 *                   accountNumber / UUID драфта)
 * @param title      отображаемое название для списка выбора
 * @param fields     краткие поля (ключ → строка)
 * @param source     источник находки — уйдёт в FactSource на Этапе 3
 */
public record SearchHit(String entityType, String id, String title,
                        Map<String, String> fields, SearchSource source) {

    public String dedupKey() {
        return source + ":" + entityType + ":" + id;
    }
}
