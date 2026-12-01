package com.enerjy.bankService.bank;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 2: синтетика с фиксированным seed — воспроизводимое демо (инвариант 3).
 */
class SyntheticDataGeneratorTest {

    @Test
    void deterministicWithFixedSeed() {
        SyntheticDataGenerator first = new SyntheticDataGenerator();
        SyntheticDataGenerator second = new SyntheticDataGenerator();
        assertEquals(first.allTransactions(), second.allTransactions(),
                "Один seed — одинаковые данные от запуска к запуску");
    }

    @Test
    void about500TransactionsOnOneAccount() {
        List<TransactionDto> txns = new SyntheticDataGenerator().allTransactions();
        assertEquals(500, txns.size());
        assertEquals(500, txns.stream().map(TransactionDto::txnId).distinct().count(),
                "txnId уникальны");
        assertTrue(txns.stream().allMatch(t -> SyntheticDataGenerator.ACCOUNT_ID.equals(t.accountId())));
        assertTrue(txns.stream().allMatch(t -> t.counterpartyUnp().matches("^19[0-9]{7}$")),
                "УНП синтетические: 191xxxxxx..197xxxxxx");
        assertTrue(txns.stream().allMatch(t -> java.util.Set.of(
                        "ООО «Синтетика Плюс»", "ИП «Кофе и Точка»", "ООО «Поставщик-Синт»",
                        "ООО «Реклама-Синтез»", "ИП «СтройМатериалы+»", "ООО «ЛогистикаПро»",
                        "ИП «Клиент-Демо»").contains(t.counterpartyName())),
                "Только вымышленные контрагенты из фиксированного списка");
    }

    @Test
    void searchFiltersByDatesAndQuery() {
        SyntheticDataGenerator gen = new SyntheticDataGenerator();
        SearchTransactionsRequest request = new SearchTransactionsRequest(
                SyntheticDataGenerator.ACCOUNT_ID,
                SyntheticDataGenerator.HISTORY_START,
                java.time.Instant.parse("2026-12-31T00:00:00Z"),
                "Кофе", null, null, 0, 20);
        SearchTransactionsResponse response = gen.search(request);
        assertTrue(response.totalElements() > 0, "По подстроке «Кофе» найден ИП «Кофе и Точка»");
        assertTrue(response.items().stream()
                .allMatch(t -> t.counterpartyName().contains("Кофе")));
    }
}
