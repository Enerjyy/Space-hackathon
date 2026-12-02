package com.enerjy.bankService.bank.api;

/** Баланс счёта (GET /api/v1/accounts/{accountNumber}/balance). */
public record BalanceDto(
        String accountNumber,
        long clientId,
        Currency currency,
        String balance) {

    public record Currency(String code, String alphaCode) {
    }
}
