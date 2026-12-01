package com.enerjy.bankService.bank;

import java.time.Instant;

/** Транзакция (§4.2). amountMinor всегда >= 0, направление задаёт direction. */
public record TransactionDto(
        String txnId,
        Instant ts,
        long amountMinor,
        String currency,
        Direction direction,
        String counterpartyName,
        String counterpartyUnp,
        String category,
        String accountId,
        Status status
) {

    public enum Direction { IN, OUT }

    public enum Status { BOOKED, PENDING }
}
