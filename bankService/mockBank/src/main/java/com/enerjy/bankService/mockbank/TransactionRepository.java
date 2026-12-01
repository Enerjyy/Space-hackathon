package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import com.enerjy.bankService.bank.TransactionDto;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Поиск по mb_transactions (MOCK_BANK_PLAN §5). Детерминированный, с фильтрами
 * и пагинацией — как у настоящего банка.
 */
@Repository
@RequiredArgsConstructor
public class TransactionRepository {

    private final JdbcTemplate jdbc;

    public SearchTransactionsResponse search(SearchTransactionsRequest request) {
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        where.add("account_id = ?");
        args.add(request.accountId());
        if (request.dateFrom() != null) {
            where.add("ts >= ?");
            args.add(Timestamp.from(request.dateFrom()));
        }
        if (request.dateTo() != null) {
            where.add("ts <= ?");
            args.add(Timestamp.from(request.dateTo()));
        }
        if (request.counterpartyUnp() != null && !request.counterpartyUnp().isBlank()) {
            where.add("counterparty_unp = ?");
            args.add(request.counterpartyUnp());
        }
        if (request.category() != null && !request.category().isBlank()) {
            where.add("category = ?");
            args.add(request.category());
        }
        if (request.query() != null && !request.query().isBlank()) {
            where.add("(lower(counterparty_name) LIKE ? OR lower(category) LIKE ?)");
            String like = "%" + request.query().toLowerCase() + "%";
            args.add(like);
            args.add(like);
        }
        String whereSql = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);

        long total = jdbc.queryForObject("SELECT count(*) FROM mb_transactions" + whereSql, Long.class, args.toArray());
        int page = Math.max(0, request.page());
        int size = request.size() > 0 ? request.size() : 20;
        int totalPages = size > 0 ? (int) Math.ceil((double) total / size) : 1;

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add(page * size);
        List<TransactionDto> items = jdbc.query(
                "SELECT txn_id, ts, amount_minor, currency, direction, counterparty_name, "
                        + "counterparty_unp, category, account_id, status "
                        + "FROM mb_transactions" + whereSql + " ORDER BY ts DESC LIMIT ? OFFSET ?",
                (rs, n) -> new TransactionDto(
                        rs.getString("txn_id"),
                        rs.getTimestamp("ts").toInstant(),
                        rs.getLong("amount_minor"),
                        rs.getString("currency"),
                        TransactionDto.Direction.valueOf(rs.getString("direction")),
                        rs.getString("counterparty_name"),
                        rs.getString("counterparty_unp"),
                        rs.getString("category"),
                        rs.getString("account_id"),
                        TransactionDto.Status.valueOf(rs.getString("status"))),
                pageArgs.toArray());

        return new SearchTransactionsResponse(items, page, size, total, totalPages);
    }

    public int count() {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM mb_transactions", Integer.class);
        return n == null ? 0 : n;
    }

    /** Идемпотентное сидирование 500 транзакций (fixed seed). */
    public int seedIfEmpty(List<TransactionDto> transactions) {
        if (count() > 0) {
            return 0;
        }
        int inserted = 0;
        for (TransactionDto t : transactions) {
            inserted += jdbc.update(
                    "INSERT INTO mb_transactions (txn_id, ts, amount_minor, currency, direction, "
                            + "counterparty_name, counterparty_unp, category, account_id, status) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (txn_id) DO NOTHING",
                    t.txnId(), Timestamp.from(t.ts()), t.amountMinor(), t.currency(),
                    t.direction().name(), t.counterpartyName(), t.counterpartyUnp(),
                    t.category(), t.accountId(), t.status().name());
        }
        return inserted;
    }
}