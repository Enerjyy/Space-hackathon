/**
 * Слой данных банка: интерфейс {@code BankPort} и его реализации.
 * ADR-3 (Wave 5): {@code mock} -> {@code HttpClientBankAdapter} (HTTP к отдельному
 * сервису мок-банка); {@code MockBankAdapter} остаётся in-memory fake для тестов.
 * Общий доменный код (DTO, Envelope, enum'ы, ContractValidator, SyntheticDataGenerator,
 * Contracts) вынесен в модуль {@code :shared} (тот же пакет {@code ...bankService.bank}).
 */
package com.enerjy.bankService.bank;