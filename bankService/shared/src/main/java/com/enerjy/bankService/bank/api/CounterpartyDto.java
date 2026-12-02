package com.enerjy.bankService.bank.api;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Контрагент клиента (GET /api/v1/clients/{id}/counterparties). */
public record CounterpartyDto(
        @JsonProperty("counterparty_id") String counterpartyId,
        String name,
        String unp,
        String account,
        String bank,
        String bic) {
}
