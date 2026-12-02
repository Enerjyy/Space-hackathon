package com.enerjy.bankService.bank.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Читает данные API из архива и ×10-набор (ADR-12/ADR-15):
 * {@code bank-api/fixtures/*} (дословно из docx) + {@code bank-api/generated/*}
 * (детерминированный генератор). Один и тот же dataset используют мок-банк
 * (сидирование БД) и in-memory fake для тестов bankService.
 */
public final class BankApiDataset {

    public static final DateTimeFormatter DOC_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final Path root;
    private final Map<Long, ClientDto> clients = new LinkedHashMap<>();
    private final Map<Long, List<CounterpartyDto>> counterparties = new LinkedHashMap<>();
    /** Все строки балансов дословно (в архиве бывают дубли счетов). */
    private final List<BalanceDto> balanceRows = new ArrayList<>();
    /** Быстрый доступ по номеру счёта: первая строка побеждает (детерминированно). */
    private final Map<String, BalanceDto> balances = new LinkedHashMap<>();
    private final Map<Long, List<DocumentDto>> documents = new LinkedHashMap<>();

    public BankApiDataset() {
        this(null, true);
    }

    public BankApiDataset(String configuredRoot) {
        this(configuredRoot, true);
    }

    /** @param includeGenerated false — только дословные fixtures (для генератора ×10). */
    public BankApiDataset(String configuredRoot, boolean includeGenerated) {
        this.root = locate(configuredRoot);
        loadFixtures();
        if (includeGenerated) {
            loadGenerated();
        }
    }

    public Path root() {
        return root;
    }

    private static Path locate(String configuredRoot) {
        if (configuredRoot != null && !configuredRoot.isBlank()) {
            Path path = Path.of(configuredRoot);
            if (!Files.isDirectory(path)) {
                throw new IllegalStateException("bank-api путь не найден: " + configuredRoot);
            }
            return path.toAbsolutePath().normalize();
        }
        for (String candidate : new String[]{"bank-api", "../bank-api", "../../bank-api"}) {
            Path path = Path.of(candidate);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().normalize();
            }
        }
        throw new IllegalStateException("Не найден каталог bank-api/ (fixtures + generated)");
    }

    // ==================== загрузка ====================

    private void loadFixtures() {
        Path fixtures = root.resolve("fixtures");
        if (!Files.isDirectory(fixtures)) {
            return;
        }
        readClients(fixtures.resolve("clients.json"));
        readCounterparties(fixtures.resolve("counterparties.json"));
        readBalances(fixtures.resolve("balances.json"));
        try (Stream<Path> files = Files.list(fixtures)) {
            files.filter(p -> p.getFileName().toString().startsWith("documents-"))
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .forEach(this::readDocumentsFile);
        } catch (IOException e) {
            throw new IllegalStateException("Не читается каталог fixtures: " + fixtures, e);
        }
    }

    private void loadGenerated() {
        Path generated = root.resolve("generated");
        if (!Files.isDirectory(generated)) {
            return;
        }
        readClients(generated.resolve("clients.json"));
        readCounterparties(generated.resolve("counterparties.json"));
        readBalances(generated.resolve("balances.json"));
        readGeneratedDocuments(generated.resolve("documents.json"));
    }

    private void readClients(Path file) {
        if (!Files.isRegularFile(file)) {
            return;
        }
        JsonNode rootNode = read(file);
        JsonNode array = rootNode.path("clients");
        if (!array.isArray()) {
            return;
        }
        for (JsonNode node : array) {
            ClientDto client = MAPPER.treeToValue(node, ClientDto.class);
            clients.put(client.id(), client);
        }
    }

    private void readCounterparties(Path file) {
        if (!Files.isRegularFile(file)) {
            return;
        }
        JsonNode rootNode = read(file);
        Map<String, List<CounterpartyDto>> byId = new LinkedHashMap<>();
        JsonNode list = rootNode.path("counterparties");
        if (list.isArray()) {
            for (JsonNode node : list) {
                CounterpartyDto cp = MAPPER.treeToValue(node, CounterpartyDto.class);
                byId.computeIfAbsent(cp.counterpartyId(), k -> new ArrayList<>()).add(cp);
            }
        }
        JsonNode links = rootNode.path("links");
        if (links.isArray()) {
            for (JsonNode link : links) {
                long clientId = link.path("clientId").asLong();
                String cpId = link.path("counterpartyId").asString();
                for (CounterpartyDto cp : byId.getOrDefault(cpId, List.of())) {
                    counterparties.computeIfAbsent(clientId, k -> new ArrayList<>()).add(cp);
                }
            }
        }
    }

    private void readBalances(Path file) {
        if (!Files.isRegularFile(file)) {
            return;
        }
        JsonNode rootNode = read(file);
        JsonNode array = rootNode.path("balances");
        if (!array.isArray()) {
            return;
        }
        for (JsonNode node : array) {
            long clientId = node.path("clientId").asLong();
            String account = node.path("accountNumber").asString();
            BalanceDto balance = new BalanceDto(account, clientId,
                    MAPPER.treeToValue(node.path("currency"), BalanceDto.Currency.class),
                    node.path("balance").asString());
            balances.putIfAbsent(account, balance);
            balanceRows.add(balance);
        }
    }

    private void readDocumentsFile(Path file) {
        String name = file.getFileName().toString();
        long clientId;
        try {
            clientId = Long.parseLong(name.substring("documents-".length(), name.length() - ".json".length()));
        } catch (NumberFormatException e) {
            return;
        }
        JsonNode rootNode = read(file);
        JsonNode array = rootNode.path("documents");
        if (array.isArray()) {
            for (JsonNode node : array) {
                addDocument(clientId, MAPPER.treeToValue(node, DocumentDto.class));
            }
        }
    }

    private void readGeneratedDocuments(Path file) {
        if (!Files.isRegularFile(file)) {
            return;
        }
        JsonNode byClient = read(file).path("documentsByClient");
        byClient.propertyNames().forEach(key -> {
            long clientId = Long.parseLong(key);
            for (JsonNode node : byClient.path(key)) {
                addDocument(clientId, MAPPER.treeToValue(node, DocumentDto.class));
            }
        });
    }

    private void addDocument(long clientId, DocumentDto document) {
        documents.computeIfAbsent(clientId, k -> new ArrayList<>()).add(document);
    }

    private static JsonNode read(Path file) {
        try {
            return MAPPER.readTree(Files.readString(file));
        } catch (IOException e) {
            throw new IllegalStateException("Не читается JSON " + file, e);
        }
    }

    // ==================== чтение ====================

    public Optional<ClientDto> client(long clientId) {
        return Optional.ofNullable(clients.get(clientId));
    }

    public List<ClientDto> allClients() {
        return List.copyOf(clients.values());
    }

    public List<CounterpartyDto> counterparties(long clientId) {
        return List.copyOf(counterparties.getOrDefault(clientId, List.of()));
    }

    public List<CounterpartyDto> counterparties(long clientId, String unp, String name) {
        String needle = name == null ? null : name.trim().toLowerCase();
        return counterparties(clientId).stream()
                .filter(cp -> unp == null || unp.isBlank() || unp.trim().equals(cp.unp()))
                .filter(cp -> needle == null || needle.isBlank()
                        || cp.name().toLowerCase().contains(needle))
                .toList();
    }

    public List<CounterpartyDto> allCounterparties() {
        List<CounterpartyDto> all = new ArrayList<>();
        counterparties.values().forEach(all::addAll);
        return List.copyOf(all);
    }

    public Map<Long, List<CounterpartyDto>> counterpartiesByClient() {
        return Map.copyOf(counterparties);
    }

    public Optional<BalanceDto> balance(String accountNumber) {
        return Optional.ofNullable(balances.get(accountNumber));
    }

    public List<BalanceDto> allBalances() {
        return List.copyOf(balanceRows);
    }

    public List<DocumentDto> documents(long clientId) {
        return List.copyOf(documents.getOrDefault(clientId, List.of()));
    }

    public List<DocumentDto> documents(long clientId, DocumentFilter filter) {
        List<DocumentDto> matched = documents.getOrDefault(clientId, List.of()).stream()
                .filter(d -> filter.docType() == null || filter.docType().isBlank()
                        || filter.docType().equals(d.docType()))
                .filter(d -> filter.statusId() == null || filter.statusId() == d.status().id())
                .filter(d -> filter.isFavorite() == null || filter.isFavorite() == d.isFavorite())
                .filter(d -> inPeriod(d, filter.dateFrom(), filter.dateTo()))
                .sorted(Comparator.comparingLong(DocumentDto::id).reversed())
                .toList();
        int limit = filter.limit() <= 0 ? 20 : Math.min(filter.limit(), 100);
        int offset = Math.max(0, filter.offset());
        int from = Math.min(offset, matched.size());
        int to = Math.min(from + limit, matched.size());
        return matched.subList(from, to);
    }

    private static boolean inPeriod(DocumentDto document, LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return true;
        }
        String raw = document.attribute("COMMON_COLUMNS_DOC_DATE");
        if (raw == null) {
            return false;
        }
        LocalDate date;
        try {
            date = LocalDate.parse(raw, DOC_DATE);
        } catch (DateTimeParseException e) {
            return false;
        }
        return (from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to));
    }

    public List<DocumentDto> allDocuments() {
        List<DocumentDto> all = new ArrayList<>();
        documents.values().forEach(all::addAll);
        return List.copyOf(all);
    }

    public Map<Long, List<DocumentDto>> documentsByClient() {
        return Map.copyOf(documents);
    }

    /** Уникальные УНП клиентов/контрагентов — для проверок консистентности. */
    public Set<String> clientUnps() {
        Set<String> set = new LinkedHashSet<>();
        clients.values().forEach(c -> set.add(c.unp()));
        return set;
    }
}
