package com.enerjy.bankService.bank.api;

import java.util.List;
import java.util.Map;

/**
 * Ответ универсального поиска банка: список совпадений
 * {@code {entityType, id, title, fields}} (ADR-17). entityType —
 * DOCUMENT/COUNTERPARTY/CLIENT/ACCOUNT; fields — краткие поля для списка
 * выбора (ключ → строка), может отсутствовать.
 */
public record UniversalSearchResponse(List<Match> matches) {

    public record Match(String entityType, String id, String title, Map<String, String> fields) {

        public static Match of(String entityType, String id, String title,
                               Map<String, String> fields) {
            return new Match(entityType, id, title,
                    fields == null || fields.isEmpty() ? null : Map.copyOf(fields));
        }
    }

    public static UniversalSearchResponse empty() {
        return new UniversalSearchResponse(List.of());
    }
}
