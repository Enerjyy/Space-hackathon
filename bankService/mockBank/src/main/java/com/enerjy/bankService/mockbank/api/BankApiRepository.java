package com.enerjy.bankService.mockbank.api;

import com.enerjy.bankService.bank.api.BalanceDto;
import com.enerjy.bankService.bank.api.BankApiDataset;
import com.enerjy.bankService.bank.api.ClientDto;
import com.enerjy.bankService.bank.api.CounterpartyDto;
import com.enerjy.bankService.bank.api.DocumentDto;
import com.enerjy.bankService.bank.api.DocumentFilter;
import com.enerjy.bankService.bank.api.UniversalSearchMatches;
import com.enerjy.bankService.bank.api.UniversalSearchResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import static com.enerjy.bankService.bank.api.UniversalSearchMatches.fold;

/**
 * Хранилище нового API банка (mb_clients/.../mb_documents).
 * Сидирование идемпотентно: если mb_clients пуст — заливаем fixtures + ×10.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class BankApiRepository {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final TypeReference<List<DocumentDto.Attribute>> ATTRIBUTES = new TypeReference<>() {
    };
    private static final DateTimeFormatter DOC_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final JdbcTemplate jdbc;

    // ==================== сидирование ====================

    @Transactional
    public int seedIfEmpty(BankApiDataset dataset) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM mb_clients", Integer.class);
        if (count != null && count > 0) {
            log.info("Мок-банк API: данные уже есть ({} клиентов)", count);
            return 0;
        }
        int clients = 0;
        for (ClientDto client : dataset.allClients()) {
            insertClient(client);
            clients++;
        }
        Map<String, Long> cpRows = new LinkedHashMap<>();
        for (CounterpartyDto cp : distinctCounterparties(dataset)) {
            long rowId = insertCounterparty(cp);
            cpRows.put(cp.counterpartyId() + "|" + cp.account(), rowId);
        }
        dataset.counterpartiesByClient().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> e.getValue().forEach(cp -> jdbc.update(
                        "INSERT INTO mb_client_counterparties (client_id, row_id) VALUES (?, ?) "
                                + "ON CONFLICT DO NOTHING",
                        e.getKey(), cpRows.get(cp.counterpartyId() + "|" + cp.account()))));
        for (BalanceDto balance : dataset.allBalances()) {
            jdbc.update("INSERT INTO mb_balances (client_id, account_number, currency_code, "
                            + "currency_alpha, balance) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                    balance.clientId(), balance.accountNumber(), balance.currency().code(),
                    balance.currency().alphaCode(), new BigDecimal(balance.balance()));
        }
        int documents = 0;
        for (Map.Entry<Long, List<DocumentDto>> entry
                : new TreeMap<>(dataset.documentsByClient()).entrySet()) {
            for (DocumentDto document : entry.getValue().stream()
                    .sorted(Comparator.comparingLong(DocumentDto::id)).toList()) {
                insertDocument(entry.getKey(), document);
                insertHistory(document.id(), document.status(), "сидирование");
                documents++;
            }
        }
        log.info("Мок-банк API: засидировано {} клиентов, {} документов", clients, documents);
        return clients;
    }

    /** Уникальные строки контрагентов (CP-007/CP-010 в архиве дублируются счетами). */
    private static List<CounterpartyDto> distinctCounterparties(BankApiDataset dataset) {
        Map<String, CounterpartyDto> unique = new LinkedHashMap<>();
        dataset.allCounterparties().forEach(cp ->
                unique.putIfAbsent(cp.counterpartyId() + "|" + cp.account(), cp));
        return List.copyOf(unique.values());
    }

    private void insertClient(ClientDto c) {
        jdbc.update("INSERT INTO mb_clients (id, name, unp, branch_id, branch_bic, branch_name, "
                        + "type_id, type_name_short, type_description, address, country, region, zip, "
                        + "chief_name, chief_phone) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                c.id(), c.name(), c.unp(),
                c.branch().id(), c.branch().bic(), c.branch().nameBic(),
                c.type() == null ? null : c.type().id(),
                c.type() == null ? null : c.type().nameShort(),
                c.type() == null ? null : c.type().description(),
                c.lawAddress() == null ? null : c.lawAddress().address(),
                c.lawAddress() == null ? null : c.lawAddress().country(),
                c.lawAddress() == null ? null : c.lawAddress().region(),
                c.lawAddress() == null ? null : c.lawAddress().zip(),
                c.contacts() == null ? null : c.contacts().chiefName(),
                c.contacts() == null ? null : c.contacts().chiefPhone());
        if (c.accounts() != null) {
            for (String account : c.accounts()) {
                jdbc.update("INSERT INTO mb_client_accounts (client_id, account_number) VALUES (?, ?) "
                        + "ON CONFLICT DO NOTHING", c.id(), account);
            }
        }
    }

    private long insertCounterparty(CounterpartyDto cp) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO mb_counterparties (counterparty_id, name, unp, account, bank, bic) "
                            + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                    new String[]{"row_id"});
            ps.setString(1, cp.counterpartyId());
            ps.setString(2, cp.name());
            ps.setString(3, cp.unp());
            ps.setString(4, cp.account());
            ps.setString(5, cp.bank());
            ps.setString(6, cp.bic());
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key != null) {
            return key.longValue();
        }
        return jdbc.queryForObject("SELECT row_id FROM mb_counterparties "
                        + "WHERE counterparty_id = ? AND account = ?", Long.class,
                cp.counterpartyId(), cp.account());
    }

    private void insertDocument(long clientId, DocumentDto d) {
        jdbc.update("INSERT INTO mb_documents (id, client_id, doc_type, status_id, status_name, "
                        + "status_business_description, status_icon_name, status_color, customer_creator_id, "
                        + "post_client_creator_id, service_type, is_favorite, attributes) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)",
                d.id(), clientId, d.docType(), d.status().id(), d.status().name(),
                d.status().businessDescription(), d.status().iconName(), d.status().statusColor(),
                d.customerCreatorId(), d.postClientCreatorId(), d.serviceType(), d.isFavorite(),
                MAPPER.writeValueAsString(d.attributes() == null ? List.of() : d.attributes()));
    }

    private void insertHistory(long documentId, DocumentDto.Status status, String reason) {
        jdbc.update("INSERT INTO mb_document_status_history (document_id, status_id, status_name, reason) "
                + "VALUES (?, ?, ?, ?)", documentId, status.id(), status.name(), reason);
    }

    // ==================== чтение ====================

    public Optional<ClientDto> findClient(long clientId) {
        List<ClientDto> rows = jdbc.query("SELECT * FROM mb_clients WHERE id = ?", (rs, n) ->
                new ClientDto(rs.getLong("id"), rs.getString("name"),
                        new ClientDto.Branch(rs.getInt("branch_id"), rs.getString("branch_bic"),
                                rs.getString("branch_name")),
                        rs.getString("unp"),
                        new ClientDto.Type((Integer) rs.getObject("type_id"),
                                rs.getString("type_name_short"), rs.getString("type_description")),
                        new ClientDto.LawAddress(rs.getString("address"), rs.getString("country"),
                                rs.getString("region"), rs.getString("zip")),
                        new ClientDto.Contacts(rs.getString("chief_name"), rs.getString("chief_phone")),
                        accounts(clientId)), clientId);
        return rows.stream().findFirst();
    }

    private List<String> accounts(long clientId) {
        return jdbc.query("SELECT account_number FROM mb_client_accounts WHERE client_id = ? "
                + "ORDER BY account_number", (rs, n) -> rs.getString(1), clientId);
    }

    public List<CounterpartyDto> findCounterparties(long clientId, String unp, String name) {
        String sql = "SELECT c.counterparty_id, c.name, c.unp, c.account, c.bank, c.bic "
                + "FROM mb_counterparties c JOIN mb_client_counterparties l ON l.row_id = c.row_id "
                + "WHERE l.client_id = ? ORDER BY c.counterparty_id, c.account";
        return jdbc.query(sql, (rs, n) -> new CounterpartyDto(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)), clientId)
                .stream()
                .filter(cp -> unp == null || unp.isBlank() || unp.trim().equals(cp.unp()))
                .filter(cp -> name == null || name.isBlank()
                        || cp.name().toLowerCase().contains(name.trim().toLowerCase()))
                .toList();
    }

    public Optional<BalanceDto> findBalance(String accountNumber) {
        return jdbc.query("SELECT client_id, account_number, currency_code, currency_alpha, balance "
                                + "FROM mb_balances WHERE account_number = ? ORDER BY client_id LIMIT 1",
                        (rs, n) -> new BalanceDto(rs.getString("account_number"), rs.getLong("client_id"),
                                new BalanceDto.Currency(rs.getString("currency_code"),
                                        rs.getString("currency_alpha")),
                                rs.getBigDecimal("balance").setScale(2).toPlainString()),
                        accountNumber)
                .stream().findFirst();
    }

    public List<DocumentDto> findDocuments(long clientId, DocumentFilter filter) {
        List<DocumentDto> all = jdbc.query("SELECT * FROM mb_documents WHERE client_id = ? "
                        + "ORDER BY id DESC", (rs, n) -> documentRow(rs), clientId);
        List<DocumentDto> matched = all.stream()
                .filter(d -> filter.docType() == null || filter.docType().isBlank()
                        || filter.docType().equals(d.docType()))
                .filter(d -> filter.statusId() == null || filter.statusId() == d.status().id())
                .filter(d -> filter.isFavorite() == null || filter.isFavorite() == d.isFavorite())
                .filter(d -> inPeriod(d, filter.dateFrom(), filter.dateTo()))
                .toList();
        int limit = filter.limit() <= 0 ? 20 : Math.min(filter.limit(), 100);
        int from = Math.min(Math.max(0, filter.offset()), matched.size());
        int to = Math.min(from + limit, matched.size());
        return matched.subList(from, to);
    }

    public Optional<DocumentDto> findDocument(long clientId, long documentId) {
        return jdbc.query("SELECT * FROM mb_documents WHERE client_id = ? AND id = ?",
                        (rs, n) -> documentRow(rs), clientId, documentId)
                .stream().findFirst();
    }

    public Optional<DocumentDto> findDocumentById(long documentId) {
        return jdbc.query("SELECT * FROM mb_documents WHERE id = ?",
                        (rs, n) -> documentRow(rs), documentId)
                .stream().findFirst();
    }

    private static boolean inPeriod(DocumentDto document, LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return true;
        }
        String raw = document.attribute("COMMON_COLUMNS_DOC_DATE");
        if (raw == null) {
            return false;
        }
        try {
            LocalDate date = LocalDate.parse(raw, DOC_DATE);
            return (from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to));
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private DocumentDto documentRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new DocumentDto(
                rs.getLong("id"),
                rs.getString("doc_type"),
                MAPPER.readValue(rs.getString("attributes"), ATTRIBUTES),
                new DocumentDto.Status(rs.getInt("status_id"), rs.getString("status_name"),
                        rs.getString("status_business_description"), rs.getString("status_icon_name"),
                        rs.getString("status_color")),
                rs.getLong("customer_creator_id"),
                (Long) rs.getObject("post_client_creator_id"),
                rs.getString("service_type"),
                rs.getBoolean("is_favorite"));
    }

    // ==================== универсальный поиск (ADR-17) ====================

    /**
     * Документы по значениям JSONB attributes (назначение, номер, контрагент,
     * УНП/счёт/банк контрагента, DOC_REFERENCE) — ILIKE '%…%' в SQL. Регистр
     * сворачивается через fold (translate+lower) — не зависит от локали БД.
     */
    public List<UniversalSearchResponse.Match> searchDocuments(String pattern, int limit) {
        String inList = UniversalSearchMatches.SEARCHABLE_DOCUMENT_ATTRIBUTES.stream()
                .map(name -> "'" + name + "'")
                .collect(java.util.stream.Collectors.joining(", "));
        String value = "a->>'value'";
        List<Long> ids = jdbc.query("""
                        SELECT DISTINCT d.id FROM mb_documents d
                        WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(d.attributes) a
                                      WHERE %s ILIKE %s ESCAPE '\\'
                                        AND a->>'enumName' IN (%s))
                        ORDER BY d.id
                        LIMIT ?
                        """.formatted(fold(value), fold("?"), inList),
                (rs, n) -> rs.getLong("id"), pattern, limit);
        return ids.stream()
                .map(this::findDocumentById)
                .flatMap(Optional::stream)
                .map(UniversalSearchMatches::document)
                .toList();
    }

    /** Контрагенты (имя, УНП, счёт, банк) — ILIKE '%…%' в SQL. */
    public List<UniversalSearchResponse.Match> searchCounterparties(String pattern, int limit) {
        return jdbc.query("""
                        SELECT counterparty_id, name, unp, account, bank, bic
                        FROM mb_counterparties
                        WHERE %s ILIKE %s ESCAPE '\\'
                           OR %s ILIKE %s ESCAPE '\\'
                           OR %s ILIKE %s ESCAPE '\\'
                           OR %s ILIKE %s ESCAPE '\\'
                        ORDER BY counterparty_id, account
                        LIMIT ?
                        """.formatted(fold("name"), fold("?"),
                        fold("unp"), fold("?"), fold("account"), fold("?"),
                        fold("bank"), fold("?")),
                (rs, n) -> UniversalSearchMatches.counterparty(new CounterpartyDto(
                        rs.getString("counterparty_id"), rs.getString("name"),
                        rs.getString("unp"), rs.getString("account"),
                        rs.getString("bank"), rs.getString("bic"))),
                pattern, pattern, pattern, pattern, limit);
    }

    /** Клиенты (имя, УНП) — ILIKE '%…%' в SQL. */
    public List<UniversalSearchResponse.Match> searchClients(String pattern, int limit) {
        List<Long> ids = jdbc.query("""
                        SELECT id FROM mb_clients
                        WHERE %s ILIKE %s ESCAPE '\\' OR %s ILIKE %s ESCAPE '\\'
                        ORDER BY id
                        LIMIT ?
                        """.formatted(fold("name"), fold("?"), fold("unp"), fold("?")),
                (rs, n) -> rs.getLong("id"), pattern, pattern, limit);
        return ids.stream()
                .map(this::findClient)
                .flatMap(Optional::stream)
                .map(UniversalSearchMatches::client)
                .toList();
    }

    /** Счета по номеру (клиентские счета + балансы) — ILIKE '%…%' в SQL. */
    public List<UniversalSearchResponse.Match> searchAccounts(String pattern, int limit) {
        record AccountRow(String accountNumber, long clientId) {
        }
        List<AccountRow> rows = jdbc.query("""
                        SELECT account_number, MIN(client_id) AS client_id FROM (
                            SELECT account_number, client_id FROM mb_client_accounts
                            UNION ALL
                            SELECT account_number, client_id FROM mb_balances
                        ) t
                        WHERE %s ILIKE %s ESCAPE '\\'
                        GROUP BY account_number
                        ORDER BY account_number
                        LIMIT ?
                        """.formatted(fold("account_number"), fold("?")),
                (rs, n) -> new AccountRow(rs.getString("account_number"), rs.getLong("client_id")),
                pattern, limit);
        return rows.stream()
                .map(row -> UniversalSearchMatches.account(row.accountNumber(), row.clientId(),
                        findBalance(row.accountNumber()).orElse(null)))
                .toList();
    }

    // ==================== запись ====================

    public long nextDocumentId() {
        return jdbc.queryForObject("SELECT nextval('mb_document_seq')", Long.class);
    }

    public void insertNewDocument(long id, long clientId, String docType, DocumentDto.Status status,
                                  long customerCreatorId, String serviceType,
                                  List<DocumentDto.Attribute> attributes) {
        jdbc.update("INSERT INTO mb_documents (id, client_id, doc_type, status_id, status_name, "
                        + "status_business_description, status_icon_name, status_color, customer_creator_id, "
                        + "post_client_creator_id, service_type, is_favorite, attributes) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, FALSE, ?::jsonb)",
                id, clientId, docType, status.id(), status.name(), status.businessDescription(),
                status.iconName(), status.statusColor(), customerCreatorId, clientId, serviceType,
                MAPPER.writeValueAsString(attributes));
        insertHistory(id, status, "создан");
    }

    public void updateAttributes(long documentId, List<DocumentDto.Attribute> attributes, Boolean favorite) {
        jdbc.update("UPDATE mb_documents SET attributes = ?::jsonb, "
                        + "is_favorite = COALESCE(?, is_favorite), updated_at = now() WHERE id = ?",
                MAPPER.writeValueAsString(attributes), favorite, documentId);
    }

    public void updateStatus(long documentId, DocumentDto.Status status, String reason) {
        jdbc.update("UPDATE mb_documents SET status_id = ?, status_name = ?, "
                        + "status_business_description = ?, status_icon_name = ?, status_color = ?, "
                        + "updated_at = now() WHERE id = ?",
                status.id(), status.name(), status.businessDescription(), status.iconName(),
                status.statusColor(), documentId);
        insertHistory(documentId, status, reason);
    }

    public Optional<Stored> findIdempotent(String key) {
        return jdbc.query("SELECT key, operation, document_id, response FROM mb_idempotency WHERE key = ?",
                        (rs, n) -> new Stored(rs.getString("key"), rs.getString("operation"),
                                (Long) rs.getObject("document_id"), rs.getString("response")), key)
                .stream().findFirst();
    }

    public void storeIdempotent(String key, String operation, long documentId, String responseJson) {
        jdbc.update("INSERT INTO mb_idempotency (key, operation, document_id, response) "
                + "VALUES (?, ?, ?, ?::jsonb) ON CONFLICT DO NOTHING",
                key, operation, documentId, responseJson);
    }

    public void deleteAll() {
        jdbc.update("DELETE FROM mb_document_status_history");
        jdbc.update("DELETE FROM mb_idempotency");
        jdbc.update("DELETE FROM mb_documents");
        jdbc.update("DELETE FROM mb_client_counterparties");
        jdbc.update("DELETE FROM mb_counterparties");
        jdbc.update("DELETE FROM mb_balances");
        jdbc.update("DELETE FROM mb_client_accounts");
        jdbc.update("DELETE FROM mb_clients");
    }

    public record Stored(String key, String operation, Long documentId, String response) {
    }

    /** Статусы из архива (id «Отклонен» — допущение 17040, в архиве только имя). */
    public static final class Statuses {
        public static final DocumentDto.Status DRAFT = new DocumentDto.Status(
                17000, "Черновик", "Черновик не отправлен в банк", "Draft", "#8A94A6");
        public static final DocumentDto.Status ACCEPTED = new DocumentDto.Status(
                17020, "Принят банком", "Документ принят банком", "InProgress", "#2B7DE9");
        public static final DocumentDto.Status EXECUTED = new DocumentDto.Status(
                17041, "Исполнен", null, "Success", "#21A19A");
        public static final DocumentDto.Status REJECTED = new DocumentDto.Status(
                17040, "Отклонен", "Отклонен банком", "Error", "#E5484D");

        private Statuses() {
        }
    }
}
