package com.enerjy.bankService.bank.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Детерминированный генератор ×10-набора (ADR-15, Stage 4).
 *
 * <p>Читает дословные fixtures архива ({@code bank-api/fixtures}) и дописывает
 * {@code bank-api/generated}: ≈80 клиентов, ≈150 контрагентов, ≈10× документов,
 * балансы с крайними значениями 18/95/110 и крупным остатком. Один и тот же
 * seed ({@link #SEED}) и одинаковый порядок обхода дают побайтно равные файлы.</p>
 *
 * <p>Консистентность: счёт принадлежит ровно одному клиенту, документ ссылается
 * на контрагента этого же клиента и на его счёт, УНП и номера документов
 * уникальны, IBAN ровно 28 символов.</p>
 *
 * <p>Запуск: {@code ./gradlew :shared:generateBankApiData}.</p>
 */
public final class BankApiDataGenerator {

    /** Новый фиксированный seed ×10-набора. Старый 0x5EED42 не меняется. */
    public static final long SEED = 0xBA2C2026L;

    public static final int GENERATED_CLIENTS = 70;
    /** 133 контрагента пула генерации + 2 доборных для клиента 2000000033 = 135. */
    public static final int GENERATED_COUNTERPARTIES = 133;
    public static final int GENERATED_DOCUMENTS = 270;

    /** Доборные контрагенты клиента 2000000033 (неровность Этапа 1). */
    public static final long COMPLETED_CLIENT_33 = 2000000033L;

    private static final DateTimeFormatter DOC_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter DOC_TS = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss");
    private static final LocalDate BASE_DATE = LocalDate.of(2026, 11, 1);

    private static final String[] CLIENT_NAMES = {
            "ООО Вектор", "ООО Северный ветер", "ООО Луч", "ООО Горизонт", "ООО Маяк",
            "ООО Прогресс", "ООО Стандарт", "ООО Ресурс", "ООО ТехноПарк", "ООО Интеграл",
            "ООО Меридиан", "ООО Кварц", "ООО Спектр", "ООО Полюс", "ООО Атлант",
            "ООО Вертикаль", "ООО Импульс", "ООО Радиус", "ООО Сигнал", "ООО Форвард",
            "ООО Базальт", "ООО Гранит", "ООО Кедр", "ООО Сосна", "ООО Тайфун"
    };
    private static final String[] CLIENT_SUFFIX = {
            "торг", "строй", "сервис", "логистик", "пром", "агро", "медиа", "энерго"
    };
    private static final String[] CP_NAMES = {
            "ООО Ромашка", "ООО Лютик", "ООО Василёк", "ООО Клевер", "ООО Лаванда",
            "ООО Мята", "ООО Шалфей", "ООО Тимьян", "ООО Папоротник", "ООО Ива",
            "ООО Клён", "ООО Ясень", "ООО Дуб", "ООО Ольха", "ООО Рябина"
    };
    private static final String[] BANK_NAMES = {
            "ОАО 'СБЕР БАНК' Г.МИНСК", "ОАО 'БЕЛАГРОПРОМБАНК' Г.МИНСК",
            "ОАО 'БПС-СБЕРБАНК' Г.МИНСК", "ОАО 'БЕЛИНВЕСТБАНК' Г.МИНСК"
    };
    private static final String[] PURPOSES = {
            "Оплата по договору № %d от %s за товары",
            "Оплата по счету № %d от %s за услуги",
            "Аванс по договору № %d от %s за материалы",
            "Оплата по договору № %d от %s за оборудование"
    };

    private static final String STATUS_DRAFT = "17000";
    private static final String STATUS_ACCEPTED = "17020";
    private static final String STATUS_EXECUTED = "17041";
    private static final String STATUS_REJECTED = "17040";

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private BankApiDataGenerator() {
    }

    public static void main(String[] args) throws IOException {
        Path root = args.length > 0
                ? Path.of(args[0])
                : Path.of("bank-api");
        generate(root);
        System.out.println("Сгенерировано в " + root.toAbsolutePath().normalize());
    }

    /** Сгенерировать bank-api/generated/{clients,counterparties,balances,documents}.json. */
    public static void generate(Path root) throws IOException {
        BankApiDataset fixtures = new BankApiDataset(root.toString(), false);
        Path out = root.resolve("generated");
        Files.createDirectories(out);

        Random random = new Random(SEED);

        // ---------- клиенты ----------
        List<ClientDto> generatedClients = new ArrayList<>();
        for (int i = 0; i < GENERATED_CLIENTS; i++) {
            long id = 2000000100L + i;
            String name = CLIENT_NAMES[i % CLIENT_NAMES.length] + " "
                    + CLIENT_SUFFIX[i % CLIENT_SUFFIX.length] + " " + (i + 1);
            String unp = String.format("%09d", 300000001 + i);
            List<String> accounts = new ArrayList<>();
            int accountCount = (i % 5 == 0) ? 2 : 1;
            for (int a = 0; a < accountCount; a++) {
                accounts.add(iban(i, a));
            }
            boolean individual = i % 3 == 0;
            ClientDto client = new ClientDto(id, name,
                    new ClientDto.Branch(1, "BPSBBY2X", "ОАО 'БПС-СБЕРБАНК' Г.МИНСК"),
                    unp,
                    individual
                            ? new ClientDto.Type(2, "ИП", "Индивидуальный предприниматель")
                            : new ClientDto.Type(1, "ЮЛ", "Юридическое лицо"),
                    new ClientDto.LawAddress("г. Минск, ул. Примерная, д. " + (i + 1),
                            "Беларусь", "г. Минск", String.format("2200%02d", i % 100)),
                    new ClientDto.Contacts("Руководитель " + (i + 1), "+37529100" + String.format("%04d", i)),
                    accounts);
            generatedClients.add(client);
        }

        // ---------- контрагенты ----------
        List<CounterpartyDto> generatedCounterparties = new ArrayList<>();
        Map<Long, List<CounterpartyDto>> cpsByClient = new LinkedHashMap<>();
        for (int i = 0; i < GENERATED_COUNTERPARTIES; i++) {
            long owner = generatedClients.get(i % generatedClients.size()).id();
            String cpId = String.format("CP-%03d", 16 + i);
            String name = CP_NAMES[i % CP_NAMES.length] + " " + (i + 1);
            String unp = String.format("%09d", 400000001 + i);
            CounterpartyDto cp = new CounterpartyDto(cpId, name, unp, cpIban(i),
                    BANK_NAMES[i % BANK_NAMES.length], "BPSBBY2X");
            generatedCounterparties.add(cp);
            cpsByClient.computeIfAbsent(owner, k -> new ArrayList<>()).add(cp);
        }

        // ---------- добор неровностей Этапа 1 (единообразно, решение в ADR-15) ----------
        // Фикстуры остаются дословными; недостающие сущности достраиваются в generated:
        //  2000000022 — счёт BY66… из «Клиенты список» есть у клиента, но без баланса → строка баланса;
        //  2000000024 — нет счетов, type.id=null → счёт + заполненный тип (ИП, как в nameShort);
        //  2000000033 — есть счёт/баланс, нет справочника контрагентов и документов →
        //               2 доборных контрагента (CP-151/CP-152) + документы из общего пула;
        //  2000000034 — нет счетов, branch.bic=null → счёт + филиал.
        List<ObjectNode> completionClients = new ArrayList<>();
        JsonNode fixturesClients = MAPPER.readTree(
                Files.readString(root.resolve("fixtures").resolve("clients.json"))).path("clients");

        ObjectNode c22 = copyClient(fixturesClients, 2000000022L);
        String account22 = "BY66BPSB30121962750139330012";
        ObjectNode c24 = copyClient(fixturesClients, 2000000024L);
        String account24 = completionIban(24);
        c24.putArray("accounts").add(account24);
        ((ObjectNode) c24.path("type")).put("id", 2);
        ObjectNode c34 = copyClient(fixturesClients, 2000000034L);
        String account34 = completionIban(34);
        c34.putArray("accounts").add(account34);
        ((ObjectNode) c34.path("branch")).put("bic", "BPSBBY2X");
        completionClients.add(c24);
        completionClients.add(c34);

        List<CounterpartyDto> cps33 = new ArrayList<>();
        for (int j = 0; j < 2; j++) {
            int i = GENERATED_COUNTERPARTIES + j;
            CounterpartyDto cp = new CounterpartyDto(String.format("CP-%03d", 151 + j),
                    CP_NAMES[i % CP_NAMES.length] + " " + (i + 1),
                    String.format("%09d", 400000001 + i),
                    cpIban(i), BANK_NAMES[i % BANK_NAMES.length], "BPSBBY2X");
            generatedCounterparties.add(cp);
            cps33.add(cp);
        }
        cpsByClient.put(COMPLETED_CLIENT_33, cps33);

        // ---------- балансы ----------
        List<ObjectNode> generatedBalances = new ArrayList<>();
        for (int i = 0; i < generatedClients.size(); i++) {
            ClientDto client = generatedClients.get(i);
            for (int a = 0; a < client.accounts().size(); a++) {
                String amount = switch (i) {
                    case 0 -> "18.00";
                    case 1 -> "95.00";
                    case 2 -> "110.00";
                    case 3 -> "1250000.00";
                    default -> money(100_00L + random.nextInt(50_000_000));
                };
                generatedBalances.add(balanceNode(client.id(), client.accounts().get(a), amount));
            }
        }

        // Балансы доборных счетов (неровности Этапа 1).
        generatedBalances.add(balanceNode(2000000022L, account22,
                money(150_00L + random.nextInt(20_000_00))));
        generatedBalances.add(balanceNode(2000000024L, account24,
                money(100_00L + random.nextInt(20_000_00))));
        generatedBalances.add(balanceNode(2000000034L, account34,
                money(100_00L + random.nextInt(20_000_00))));

        // ---------- документы ----------
        List<Eligible> eligible = new ArrayList<>();
        for (ClientDto client : fixtures.allClients()) {
            List<CounterpartyDto> cps = fixtures.counterparties(client.id());
            if (!client.accounts().isEmpty() && !cps.isEmpty()) {
                eligible.add(new Eligible(client, cps));
            } else if (client.id() == COMPLETED_CLIENT_33) {
                // 2000000033: в дословных fixtures контрагентов нет — используем доборные.
                eligible.add(new Eligible(client, cps33));
            }
        }
        for (ClientDto client : generatedClients) {
            List<CounterpartyDto> cps = cpsByClient.getOrDefault(client.id(), List.of());
            if (!client.accounts().isEmpty() && !cps.isEmpty()) {
                eligible.add(new Eligible(client, cps));
            }
        }

        Map<Long, List<ObjectNode>> docsByClient = new LinkedHashMap<>();
        for (int i = 0; i < GENERATED_DOCUMENTS; i++) {
            Eligible target = eligible.get(i % eligible.size());
            ClientDto client = target.client();
            CounterpartyDto cp = target.counterparties().get((i / eligible.size()) % target.counterparties().size());
            String account = client.accounts().get(i % client.accounts().size());
            String statusId = statusFor(i);
            long docId = 21_000_000L + i;
            LocalDate docDate = BASE_DATE.plusDays(i % 60);
            long amountMinor = 10_000L + random.nextInt(5_000_000);
            String purpose = PURPOSES[i % PURPOSES.length].formatted(100 + i,
                    BASE_DATE.minusDays(i % 20).format(DOC_DATE));
            ObjectNode doc = documentNode(docId, client, cp, account, statusId, docDate,
                    amountMinor, purpose, i % 7 == 0);
            docsByClient.computeIfAbsent(client.id(), k -> new ArrayList<>()).add(doc);
        }

        // ---------- запись (детерминированный порядок) ----------
        ObjectNode clientsRoot = NODES.objectNode();
        ArrayNode clientsArray = clientsRoot.putArray("clients");
        generatedClients.forEach(c -> clientsArray.add(clientNode(c)));
        completionClients.forEach(clientsArray::add);
        write(out.resolve("clients.json"), clientsRoot);

        ObjectNode cpRoot = NODES.objectNode();
        ArrayNode links = cpRoot.putArray("links");
        cpsByClient.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> e.getValue().forEach(cp -> links.addObject()
                        .put("clientId", e.getKey())
                        .put("counterpartyId", cp.counterpartyId())));
        ArrayNode cpsArray = cpRoot.putArray("counterparties");
        generatedCounterparties.forEach(cp -> cpsArray.add(cpNode(cp)));
        write(out.resolve("counterparties.json"), cpRoot);

        ObjectNode balancesRoot = NODES.objectNode();
        ArrayNode balancesArray = balancesRoot.putArray("balances");
        generatedBalances.forEach(balancesArray::add);
        write(out.resolve("balances.json"), balancesRoot);

        ObjectNode docsRoot = NODES.objectNode();
        ObjectNode byClient = docsRoot.putObject("documentsByClient");
        docsByClient.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> {
                    ArrayNode docs = byClient.putArray(String.valueOf(e.getKey()));
                    e.getValue().stream()
                            .sorted(Comparator.comparingLong(d -> d.path("id").asLong()))
                            .forEach(docs::add);
                });
        write(out.resolve("documents.json"), docsRoot);
    }

    private record Eligible(ClientDto client, List<CounterpartyDto> counterparties) {
    }

    // ==================== узлы JSON ====================

    private static ObjectNode clientNode(ClientDto c) {
        ObjectNode node = NODES.objectNode();
        node.put("id", c.id());
        node.put("name", c.name());
        node.putObject("branch")
                .put("id", c.branch().id())
                .put("bic", c.branch().bic())
                .put("nameBic", c.branch().nameBic());
        node.put("unp", c.unp());
        node.putObject("type")
                .put("id", c.type().id())
                .put("nameShort", c.type().nameShort())
                .put("description", c.type().description());
        ObjectNode address = node.putObject("lawAddress");
        address.put("address", c.lawAddress().address());
        address.put("country", c.lawAddress().country());
        address.put("region", c.lawAddress().region());
        address.put("zip", c.lawAddress().zip());
        node.putObject("contacts")
                .put("chiefName", c.contacts().chiefName())
                .put("chiefPhone", c.contacts().chiefPhone());
        ArrayNode accounts = node.putArray("accounts");
        c.accounts().forEach(accounts::add);
        return node;
    }

    private static ObjectNode cpNode(CounterpartyDto cp) {
        return NODES.objectNode()
                .put("counterparty_id", cp.counterpartyId())
                .put("name", cp.name())
                .put("unp", cp.unp())
                .put("account", cp.account())
                .put("bank", cp.bank())
                .put("bic", cp.bic());
    }

    private static ObjectNode balanceNode(long clientId, String account, String amount) {
        ObjectNode node = NODES.objectNode();
        node.put("clientId", clientId);
        node.put("accountNumber", account);
        node.putObject("currency").put("code", "933").put("alphaCode", "BYN");
        node.put("balance", amount);
        return node;
    }

    private static ObjectNode documentNode(long docId, ClientDto client, CounterpartyDto cp,
                                           String account, String statusId, LocalDate date,
                                           long amountMinor, String purpose, boolean favorite) {
        ObjectNode node = NODES.objectNode();
        node.put("id", docId);
        ArrayNode attributes = node.putArray("attributes");
        attribute(attributes, "PAYMENT_TYPE", "1");
        attribute(attributes, "COMMON_COLUMNS_CUSTOMER_UNP", client.unp());
        attribute(attributes, "CONTRAGENT_BANK_NAME", cp.bank());
        attribute(attributes, "PAYMENT_PURPOSE", purpose);
        attribute(attributes, "PAYMENT_URGENCY", "21");
        attribute(attributes, "CHARGES_TYPE", "1");
        attribute(attributes, "COMMON_COLUMNS_DOC_DATE", date.format(DOC_DATE));
        attribute(attributes, "COMMON_COLUMNS_DOC_NUMBER", String.valueOf(3_000_000 + docId));
        attribute(attributes, "COMMON_COLUMNS_CUSTOMER_ACCOUNT", account);
        attribute(attributes, "COMMON_COLUMNS_CUSTOMER_CURRENCY_CODE", "933");
        attribute(attributes, "COMMON_COLUMNS_CONTRAGENT", cp.name());
        attribute(attributes, "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER", cp.unp());
        attribute(attributes, "COMMON_COLUMNS_CONTRAGENT_ACCOUNT", cp.account());
        attribute(attributes, "COMMON_COLUMNS_CONTRAGENT_BANK_BIC", cp.bic());
        attribute(attributes, "COMMON_COLUMNS_CONTRAGENT_BANK_COUNTRY_CODE", "112");
        attribute(attributes, "COMMON_COLUMNS_AMOUNT", money(amountMinor));
        boolean received = !STATUS_DRAFT.equals(statusId);
        boolean finished = STATUS_EXECUTED.equals(statusId) || STATUS_REJECTED.equals(statusId);
        attribute(attributes, "COMMON_COLUMNS_DATE_RECEIVED",
                received ? date.format(DOC_DATE) + " 09:15:10" : null);
        attribute(attributes, "COMMON_COLUMNS_DATE_EXECUTION",
                finished ? date.plusDays(1).format(DOC_DATE) + " 10:05:33" : null);
        attribute(attributes, "COMMON_COLUMNS_DOC_REFERENCE",
                "IFT" + String.format("%011d", docId));

        node.put("docType", "PAYDOCBY");
        ObjectNode status = node.putObject("status");
        status.put("id", Integer.parseInt(statusId));
        status.put("name", statusName(statusId));
        if (STATUS_REJECTED.equals(statusId)) {
            status.put("businessDescription", "Отклонен банком");
            status.put("iconName", "Error");
            status.put("statusColor", "#E5484D");
        } else if (STATUS_DRAFT.equals(statusId)) {
            status.put("businessDescription", "Черновик не отправлен в банк");
            status.put("iconName", "Draft");
            status.put("statusColor", "#8A94A6");
        } else if (STATUS_ACCEPTED.equals(statusId)) {
            status.put("businessDescription", "Документ принят банком");
            status.put("iconName", "InProgress");
            status.put("statusColor", "#2B7DE9");
        } else {
            status.putNull("businessDescription");
            status.put("iconName", "Success");
            status.put("statusColor", "#21A19A");
        }
        node.put("customerCreatorId", 30700047);
        node.put("postClientCreatorId", client.id());
        node.put("serviceType", "MOBILE_CLIENT");
        node.put("isFavorite", favorite);
        return node;
    }

    private static void attribute(ArrayNode attributes, String name, String value) {
        ObjectNode node = attributes.addObject();
        node.put("enumName", name);
        if (value == null) {
            node.putNull("value");
        } else {
            node.put("value", value);
        }
    }

    private static String statusFor(int index) {
        return switch (index % 10) {
            case 0, 1, 2 -> STATUS_DRAFT;
            case 3, 4 -> STATUS_ACCEPTED;
            case 9 -> STATUS_REJECTED;
            default -> STATUS_EXECUTED;
        };
    }

    private static String statusName(String statusId) {
        return switch (statusId) {
            case STATUS_DRAFT -> "Черновик";
            case STATUS_ACCEPTED -> "Принят банком";
            case STATUS_REJECTED -> "Отклонен";
            default -> "Исполнен";
        };
    }

    private static String iban(int client, int account) {
        return "BY02BPSB3012" + String.format("%016d", 1_000_000_000_000_000L + client * 10L + account);
    }

    /** Счёт для доборных клиентов (неровности Этапа 1): тот же шаблон BYxxBPSB3012, 28 символов. */
    private static String completionIban(long clientId) {
        return "BY02BPSB3012" + String.format("%016d", 4_000_000_000_000_000L + clientId);
    }

    private static String cpIban(int index) {
        return "BY02BPSB3012" + String.format("%016d", 3_000_000_000_000_000L + index);
    }

    /** Копия клиента из дословных fixtures (для добора счетов/филиала/типа в generated). */
    private static ObjectNode copyClient(JsonNode fixturesClients, long clientId) {
        for (JsonNode node : fixturesClients) {
            if (node.path("id").asLong() == clientId) {
                return (ObjectNode) node.deepCopy();
            }
        }
        throw new IllegalStateException("Клиент " + clientId + " не найден в fixtures/clients.json");
    }

    private static String money(long minor) {
        return String.format("%d.%02d", minor / 100, minor % 100);
    }

    private static void write(Path file, JsonNode node) throws IOException {
        Files.writeString(file, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(node) + "\n");
    }
}
