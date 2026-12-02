package com.enerjy.bankService.agent.search;

/**
 * Источник находки универсального поиска (ADR-17, Этап 2): банк (через
 * {@code BankApiPort}) или локальная БД bankService (payment_draft /
 * document_draft). На Этапе 3 превращается в FactSource находки.
 */
public enum SearchSource {
    /** Найдено банком через API (записано в trace_api_call). */
    BANK,
    /** Найдено локально в БД bankService (черновики платежей/документов). */
    LOCAL
}
