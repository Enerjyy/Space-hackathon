package com.enerjy.bankService.bank.api;

import java.util.List;
import java.util.Map;

/**
 * Сборка находок универсального поиска из DTO архива (ADR-17). Используется и
 * мок-банком (SQL нашёл id → собираем fields), и in-memory fake — чтобы у обоих
 * была одна и та же форма {@code {entityType, id, title, fields}}.
 *
 * <p>Поисковые поля документов (список зафиксирован в ADR-17): назначение,
 * номер, контрагент, УНП контрагента, счёт/банк контрагента, DOC_REFERENCE —
 * значения JSONB {@code attributes}.</p>
 */
public final class UniversalSearchMatches {

    /** Реквизиты документов, по которым ищет поиск (ADR-17). */
    public static final List<String> SEARCHABLE_DOCUMENT_ATTRIBUTES = List.of(
            "PAYMENT_PURPOSE",
            "COMMON_COLUMNS_DOC_NUMBER",
            "COMMON_COLUMNS_CONTRAGENT",
            "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER",
            "COMMON_COLUMNS_CONTRAGENT_ACCOUNT",
            "CONTRAGENT_BANK_NAME",
            "COMMON_COLUMNS_DOC_REFERENCE");

    private UniversalSearchMatches() {
    }

    // ==================== регистронезависимость, не зависящая от локали БД ====================
    // ILIKE сворачивает регистр по локали базы: у embedded PG (locale C) кириллица
    // не сворачивается, поэтому обе стороны сравнения приводим к нижнему регистру
    // сами — translate(lower(expr)) работает на любой локали. ILIKE сохранён по ТЗ.

    /** Заглавные кириллические буквы (включая Ё) для сворачивания. */
    public static final String FOLD_FROM = "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ";
    /** Строчные кириллические буквы (включая ё). */
    public static final String FOLD_TO = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя";

    /** SQL-выражение, приводящее строку к нижнему регистру на любой локали. */
    public static String fold(String sqlExpression) {
        return "translate(lower(" + sqlExpression + "), '" + FOLD_FROM + "', '" + FOLD_TO + "')";
    }

    /** '%…%' с экранированием % _ \ внутри запроса пользователя. */
    public static String likePattern(String query) {
        String escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /** Совпадает ли документ хоть с одним поисковым значением (регистр не важен). */
    public static boolean documentMatches(DocumentDto document, String lowerQuery) {
        if (document.attributes() == null || lowerQuery == null || lowerQuery.isBlank()) {
            return false;
        }
        return document.attributes().stream()
                .anyMatch(a -> SEARCHABLE_DOCUMENT_ATTRIBUTES.contains(a.enumName())
                        && a.value() != null
                        && a.value().toLowerCase().contains(lowerQuery));
    }

    /** Совпадает ли контрагент (имя, УНП, счёт, банк — регистр не важен). */
    public static boolean counterpartyMatches(CounterpartyDto cp, String lowerQuery) {
        return anyContains(lowerQuery, cp.name(), cp.unp(), cp.account(), cp.bank());
    }

    /** Совпадает ли клиент (имя, УНП — регистр не важен). */
    public static boolean clientMatches(ClientDto client, String lowerQuery) {
        return anyContains(lowerQuery, client.name(), client.unp());
    }

    /** Совпадает ли счёт (номер — регистр не важен). */
    public static boolean accountMatches(String accountNumber, String lowerQuery) {
        return accountNumber != null && lowerQuery != null && !lowerQuery.isBlank()
                && accountNumber.toLowerCase().contains(lowerQuery);
    }

    private static boolean anyContains(String lowerQuery, String... values) {
        if (lowerQuery == null || lowerQuery.isBlank()) {
            return false;
        }
        for (String value : values) {
            if (value != null && value.toLowerCase().contains(lowerQuery)) {
                return true;
            }
        }
        return false;
    }

    // ==================== сборка Match ====================

    public static UniversalSearchResponse.Match document(DocumentDto d) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("docType", d.docType());
        fields.put("docNumber", text(d.attribute("COMMON_COLUMNS_DOC_NUMBER"),
                d.docType() + " " + d.id()));
        fields.put("status", d.status() == null ? null : d.status().name());
        fields.put("date", d.attribute("COMMON_COLUMNS_DOC_DATE"));
        fields.put("counterparty", d.attribute("COMMON_COLUMNS_CONTRAGENT"));
        fields.put("counterpartyUnp", d.attribute(
                "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER"));
        fields.put("amount", d.attribute("COMMON_COLUMNS_AMOUNT"));
        fields.put("purpose", d.attribute("PAYMENT_PURPOSE"));
        String title = d.attribute("COMMON_COLUMNS_DOC_NUMBER");
        if (title == null || title.isBlank()) {
            title = d.docType() + " " + d.id();
        }
        return UniversalSearchResponse.Match.of("DOCUMENT", String.valueOf(d.id()),
                title, clean(fields));
    }

    public static UniversalSearchResponse.Match counterparty(CounterpartyDto cp) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("unp", cp.unp());
        fields.put("account", cp.account());
        fields.put("bank", cp.bank());
        fields.put("bic", cp.bic());
        return UniversalSearchResponse.Match.of("COUNTERPARTY", cp.counterpartyId(),
                cp.name(), clean(fields));
    }

    public static UniversalSearchResponse.Match client(ClientDto c) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("unp", c.unp());
        return UniversalSearchResponse.Match.of("CLIENT", String.valueOf(c.id()),
                c.name(), clean(fields));
    }

    public static UniversalSearchResponse.Match account(String accountNumber, Long clientId,
                                                        BalanceDto balance) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        if (clientId != null) {
            fields.put("clientId", String.valueOf(clientId));
        }
        if (balance != null) {
            fields.put("currency", balance.currency() == null ? null
                    : balance.currency().alphaCode());
            fields.put("balance", balance.balance());
        }
        return UniversalSearchResponse.Match.of("ACCOUNT", accountNumber,
                accountNumber, clean(fields));
    }

    private static Map<String, String> clean(Map<String, String> fields) {
        Map<String, String> result = new java.util.LinkedHashMap<>();
        fields.forEach((key, value) -> {
            if (value != null && !value.isBlank()) {
                result.put(key, value);
            }
        });
        return result;
    }

    private static String text(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() ? fallback : preferred;
    }
}
