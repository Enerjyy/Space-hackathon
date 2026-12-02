package com.enerjy.bankService.bank.api;

import java.time.LocalDate;

/** Фильтры GET /api/v1/clients/{id}/documents (как в спецификации архива). */
public record DocumentFilter(
        String docType,
        Integer statusId,
        LocalDate dateFrom,
        LocalDate dateTo,
        Boolean isFavorite,
        int limit,
        int offset) {

    public static DocumentFilter all() {
        return new DocumentFilter(null, null, null, null, null, 100, 0);
    }
}
