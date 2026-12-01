package com.enerjy.bankService.bank;

import java.util.List;

/**
 * Полезная нагрузка ответа transactions.search (§4.1, transaction.schema#/$defs/searchPayload).
 */
public record SearchTransactionsResponse(
        List<TransactionDto> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
}
