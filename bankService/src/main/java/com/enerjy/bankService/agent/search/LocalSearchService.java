package com.enerjy.bankService.agent.search;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enerjy.bankService.bank.api.UniversalSearchMatches.fold;
import static com.enerjy.bankService.bank.api.UniversalSearchMatches.likePattern;

/**
 * Локальный нечёткий поиск bankService (ADR-17, Этап 2): ILIKE '%…%' в SQL по
 * {@code payment_draft} и {@code document_draft} (то, чего нет в API банка).
 * Банковские сущности ищет мок-банк — здесь только локальные черновики.
 * Регистр сворачивается через fold (translate+lower) — не зависит от локали БД.
 */
@Slf4j
@Component
public class LocalSearchService {

    private static final String PAYMENT_DRAFT_SQL = """
            SELECT id::text, status, account_id, amount_minor, currency,
                   recipient_unp, recipient_name, purpose
            FROM payment_draft
            WHERE %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
            ORDER BY created_at DESC
            LIMIT ?
            """.formatted(fold("recipient_name"), fold("?"),
            fold("recipient_unp"), fold("?"),
            fold("purpose"), fold("?"),
            fold("account_id"), fold("?"));

    private static final String DOCUMENT_DRAFT_SQL = """
            SELECT id::text, status, doc_number, doc_date, account_number,
                   amount_minor, currency, counterparty_name, counterparty_unp,
                   counterparty_account, counterparty_bank, purpose
            FROM document_draft
            WHERE %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
               OR %s ILIKE %s ESCAPE '\\'
            ORDER BY created_at DESC
            LIMIT ?
            """.formatted(fold("counterparty_name"), fold("?"),
            fold("counterparty_unp"), fold("?"),
            fold("purpose"), fold("?"),
            fold("doc_number"), fold("?"),
            fold("account_number"), fold("?"),
            fold("counterparty_account"), fold("?"),
            fold("counterparty_bank"), fold("?"));

    private final JdbcTemplate jdbc;

    public LocalSearchService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Черновики платежей + документов по запросу (источник находок — LOCAL). */
    public List<SearchHit> search(String query, int limit) {
        String pattern = likePattern(query.trim());
        List<SearchHit> hits = new ArrayList<>();
        hits.addAll(searchPaymentDrafts(pattern, limit));
        hits.addAll(searchDocumentDrafts(pattern, limit));
        return hits;
    }

    private List<SearchHit> searchPaymentDrafts(String pattern, int limit) {
        return jdbc.query(PAYMENT_DRAFT_SQL, (rs, n) -> {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("status", rs.getString("status"));
            fields.put("recipient", rs.getString("recipient_name"));
            fields.put("recipientUnp", rs.getString("recipient_unp"));
            fields.put("amount", amount(rs.getLong("amount_minor"), rs.getString("currency")));
            fields.put("account", rs.getString("account_id"));
            fields.put("purpose", rs.getString("purpose"));
            String recipient = rs.getString("recipient_name");
            return new SearchHit("PAYMENT_DRAFT", rs.getString("id"),
                    recipient, clean(fields), SearchSource.LOCAL);
        }, pattern, pattern, pattern, pattern, limit);
    }

    private List<SearchHit> searchDocumentDrafts(String pattern, int limit) {
        return jdbc.query(DOCUMENT_DRAFT_SQL, (rs, n) -> {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("status", rs.getString("status"));
            fields.put("docNumber", rs.getString("doc_number"));
            fields.put("date", rs.getDate("doc_date") == null ? null
                    : rs.getDate("doc_date").toString());
            fields.put("counterparty", rs.getString("counterparty_name"));
            fields.put("counterpartyUnp", rs.getString("counterparty_unp"));
            fields.put("amount", amount(rs.getLong("amount_minor"), rs.getString("currency")));
            fields.put("purpose", rs.getString("purpose"));
            return new SearchHit("DOCUMENT_DRAFT", rs.getString("id"),
                    rs.getString("doc_number"), clean(fields), SearchSource.LOCAL);
        }, pattern, pattern, pattern, pattern, pattern, pattern, pattern, limit);
    }

    private static String amount(long minor, String currency) {
        return new BigDecimal(minor).movePointLeft(2).setScale(2, RoundingMode.HALF_UP)
                .toPlainString() + " " + currency;
    }

    private static Map<String, String> clean(Map<String, String> fields) {
        Map<String, String> result = new LinkedHashMap<>();
        fields.forEach((key, value) -> {
            if (value != null && !value.isBlank()) {
                result.put(key, value);
            }
        });
        return result;
    }
}
