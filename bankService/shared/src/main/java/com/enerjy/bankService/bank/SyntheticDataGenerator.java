package com.enerjy.bankService.bank;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Генератор синтетики (§6, инвариант 3): один счёт, ~500 транзакций,
 * фиксированный seed — демо воспроизводимо от запуска к запуску.
 * Никаких реальных ФИО/УНП/счетов: только вымышленные контрагенты
 * с УНП 191xxxxxx..197xxxxxx и счёт BY75SYNT...
 */
public final class SyntheticDataGenerator {

    /** Фиксированный seed: одинаковый запуск = одинаковые данные (воспроизводимое демо). */
    static final long SEED = 0x5EED42L;

    public static final String ACCOUNT_ID = "BY75SYNT00000000000000000001";
    public static final int TOTAL_TRANSACTIONS = 500;

    /** Начало истории: 2026-06-01T00:00:00Z. */
    public static final Instant HISTORY_START =
            LocalDate.of(2026, 6, 1).atStartOfDay(ZoneOffset.UTC).toInstant();

    private record Counterparty(String name, String unp) {
    }

    private static final List<Counterparty> COUNTERPARTIES = List.of(
            new Counterparty("ООО «Синтетика Плюс»", "191000001"),
            new Counterparty("ИП «Кофе и Точка»", "192000002"),
            new Counterparty("ООО «Поставщик-Синт»", "193000003"),
            new Counterparty("ООО «Реклама-Синтез»", "194000004"),
            new Counterparty("ИП «СтройМатериалы+»", "195000005"),
            new Counterparty("ООО «ЛогистикаПро»", "196000006"),
            new Counterparty("ИП «Клиент-Демо»", "197000007")
    );

    /** Категории прихода и расхода. */
    private static final String[] IN_CATEGORIES = {
            "Поступление от покупателя", "Возврат поставщику", "Прочий доход"
    };

    private static final String[] OUT_CATEGORIES = {
            "Аренда", "Закупка товара", "Зарплата сотрудникам",
            "Налоги и взносы", "Реклама и маркетинг", "Коммунальные услуги"
    };

    private final List<TransactionDto> transactions;

    public SyntheticDataGenerator() {
        Random random = new Random(SEED);
        this.transactions = generate(random);
    }

    private List<TransactionDto> generate(Random random) {
        List<TransactionDto> result = new ArrayList<>(TOTAL_TRANSACTIONS);
        for (int i = 1; i <= TOTAL_TRANSACTIONS; i++) {
            boolean incoming = random.nextInt(10) < 4; // 40% приход
            Counterparty counterparty = COUNTERPARTIES.get(random.nextInt(COUNTERPARTIES.size()));
            // Рабочие часы дня, чтобы демо выглядело правдоподобно.
            LocalTime time = LocalTime.of(8 + random.nextInt(13), random.nextInt(60));
            Instant ts = HISTORY_START
                    .plusSeconds(random.nextInt((int) java.time.Duration.ofDays(150).toSeconds()))
                    .truncatedTo(java.time.temporal.ChronoUnit.DAYS)
                    .plusSeconds(time.toSecondOfDay());
            long amountMinor = incoming
                    ? 100_000L + random.nextInt(2_400_000)      // 1 000 .. 25 00 BYN
                    : 10_000L + random.nextInt(1_190_000);      // 100 .. 12 00 BYN
            String category = incoming
                    ? IN_CATEGORIES[random.nextInt(IN_CATEGORIES.length)]
                    : OUT_CATEGORIES[random.nextInt(OUT_CATEGORIES.length)];
            result.add(new TransactionDto(
                    "txn-%06d".formatted(i),
                    ts,
                    amountMinor,
                    "BYN",
                    incoming ? TransactionDto.Direction.IN : TransactionDto.Direction.OUT,
                    counterparty.name(),
                    counterparty.unp(),
                    category,
                    ACCOUNT_ID,
                    TransactionDto.Status.BOOKED));
        }
        result.sort(java.util.Comparator.comparing(TransactionDto::ts).reversed());
        return List.copyOf(result);
    }

    public String accountId() {
        return ACCOUNT_ID;
    }

    /** Имена синтетических контрагентов (для маскирования промптов, инвариант 4). */
    public static List<String> counterpartyNames() {
        return COUNTERPARTIES.stream().map(Counterparty::name).toList();
    }

    /** Все сгенерированные транзакции (отсортированы по ts по убыванию). */
    public List<TransactionDto> allTransactions() {
        return transactions;
    }

    /**
     * Поиск с фильтрами (детерминированный).
     * query — подстрока в имени контрагента или категории (без учёта регистра);
     * counterpartyUnp, category — точные совпадения; даты — включительно.
     */
    public SearchTransactionsResponse search(SearchTransactionsRequest request) {
        Instant from = request.dateFrom() != null ? request.dateFrom() : Instant.MIN;
        Instant to = request.dateTo() != null ? request.dateTo() : Instant.MAX;
        String query = request.query() != null ? request.query().toLowerCase() : null;

        List<TransactionDto> matched = transactions.stream()
                .filter(t -> !t.ts().isBefore(from) && !t.ts().isAfter(to))
                .filter(t -> query == null || query.isBlank()
                        || t.counterpartyName().toLowerCase().contains(query)
                        || t.category().toLowerCase().contains(query))
                .filter(t -> request.counterpartyUnp() == null
                        || t.counterpartyUnp().equals(request.counterpartyUnp()))
                .filter(t -> request.category() == null || t.category().equals(request.category()))
                .toList();

        int page = Math.max(0, request.page());
        int size = request.size() > 0 ? request.size() : 20;
        int totalPages = size > 0 ? (int) Math.ceil((double) matched.size() / size) : 1;
        int fromIndex = Math.min(page * size, matched.size());
        int toIndex = Math.min(fromIndex + size, matched.size());

        return new SearchTransactionsResponse(
                matched.subList(fromIndex, toIndex),
                page,
                size,
                matched.size(),
                totalPages);
    }
}
