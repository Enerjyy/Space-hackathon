package com.enerjy.bankService.bank;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Параметры поиска транзакций (§4.2). NON_NULL — необязательные фильтры
 * не сериализуются (схема запроса запрещает null-значения).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SearchTransactionsRequest(
        String accountId,
        Instant dateFrom,
        Instant dateTo,
        String query,
        String counterpartyUnp,
        String category,
        int page,
        int size
) {
}
