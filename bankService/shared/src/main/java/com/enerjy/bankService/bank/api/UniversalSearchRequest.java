package com.enerjy.bankService.bank.api;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Set;

/**
 * Запрос универсального поиска банка ({@code POST /api/v1/search}, ADR-17).
 *
 * <p>{@code q} обязателен — непустая строка до 256 символов (иначе 400);
 * {@code entityTypes} — необязательное ограничение типов со стороны банка;
 * {@code limit} — необязательный лимит (1..50, по умолчанию 20). Платежи и
 * драфты ищутся локально в bankService и в этот запрос не входят.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UniversalSearchRequest(String q, List<String> entityTypes, Integer limit) {

    public static final String TYPE_DOCUMENT = "DOCUMENT";
    public static final String TYPE_COUNTERPARTY = "COUNTERPARTY";
    public static final String TYPE_CLIENT = "CLIENT";
    public static final String TYPE_ACCOUNT = "ACCOUNT";

    public static final Set<String> ENTITY_TYPES = Set.of(
            TYPE_DOCUMENT, TYPE_COUNTERPARTY, TYPE_CLIENT, TYPE_ACCOUNT);

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 50;

    /** Лимит по правилам контракта: пустой/некорректный → 20, больше 50 → 50. */
    public int effectiveLimit() {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    /** Типы, по которым банк ищет (не заданы — все четыре). */
    public Set<String> effectiveTypes() {
        if (entityTypes == null || entityTypes.isEmpty()) {
            return ENTITY_TYPES;
        }
        return Set.copyOf(entityTypes);
    }
}
