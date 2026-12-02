package com.enerjy.bankService.bank.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 4 (ADR-15): генератор ×10 детерминирован, объёмы совпадают с ТЗ,
 * данные консистентны (счёт↔клиент, документ↔контрагент, уникальные УНП/номера,
 * IBAN 28 символов), присутствуют все статусы и крайние балансы.
 */
class BankApiDataGeneratorTest {

    private static final Path SOURCE = Path.of("..", "..", "bank-api", "fixtures");

    @Test
    void generatesDeterministicallyAndConsistently(@TempDir Path temp) throws IOException {
        Path first = prepare(temp.resolve("first"));
        Path second = prepare(temp.resolve("second"));

        BankApiDataGenerator.generate(first);
        BankApiDataGenerator.generate(second);

        for (String file : List.of("clients.json", "counterparties.json",
                "balances.json", "documents.json")) {
            assertArrayEqualsBytes(first.resolve("generated").resolve(file),
                    second.resolve("generated").resolve(file), file);
        }

        BankApiDataset dataset = new BankApiDataset(first.toString());
        assertCounts(dataset);
        assertConsistency(dataset);
    }

    private Path prepare(Path root) throws IOException {
        Path fixtures = root.resolve("fixtures");
        Files.createDirectories(fixtures);
        try (Stream<Path> files = Files.list(SOURCE)) {
            for (Path file : files.toList()) {
                Files.copy(file, fixtures.resolve(file.getFileName()));
            }
        }
        return root;
    }

    private static void assertArrayEqualsBytes(Path a, Path b, String name) throws IOException {
        assertTrue(Files.exists(a), name + " не создан");
        assertEquals(Files.readString(a), Files.readString(b), name + " не детерминирован");
    }

    private static void assertCounts(BankApiDataset dataset) {
        assertEquals(80, dataset.allClients().size(), "≈80 клиентов");
        assertEquals(150, dataset.allCounterparties().size(), "≈150 контрагентов");
        assertEquals(300, dataset.allDocuments().size(), "≈10× документов");
        assertTrue(dataset.allBalances().size() >= 80, "балансы по счетам");
    }

    private static void assertConsistency(BankApiDataset dataset) {
        // IBAN ровно 28 символов + счёт принадлежит одному клиенту (в генерации).
        Set<String> accounts = new HashSet<>();
        for (ClientDto client : dataset.allClients()) {
            for (String account : client.accounts()) {
                assertEquals(28, account.length(), "IBAN " + account);
                accounts.add(account);
            }
        }
        Set<String> generatedAccounts = new HashSet<>();
        for (BalanceDto balance : dataset.allBalances()) {
            assertEquals(28, balance.accountNumber().length(), "IBAN баланса");
            if (balance.clientId() >= 2000000100L) {
                generatedAccounts.add(balance.accountNumber());
            }
        }
        for (ClientDto client : dataset.allClients()) {
            if (client.id() >= 2000000100L) {
                for (String account : client.accounts()) {
                    assertTrue(generatedAccounts.contains(account),
                            "у счёта " + account + " нет баланса");
                }
            }
        }

        // Уникальные УНП клиентов.
        Set<String> clientUnps = new HashSet<>();
        for (ClientDto client : dataset.allClients()) {
            assertTrue(clientUnps.add(client.unp()), "дубль УНП клиента " + client.unp());
        }

        // Документы: статусы все четыре, номера уникальны, счёт и контрагент — свои.
        // Дословные fixtures архива могут нарушать связность (это фиксируется в отчёте),
        // поэтому строгая проверка — для сгенерированных документов (id >= 21_000_000).
        Set<Integer> statuses = new HashSet<>();
        Set<String> docNumbers = new HashSet<>();
        for (Map.Entry<Long, List<DocumentDto>> entry : dataset.documentsByClient().entrySet()) {
            ClientDto client = dataset.client(entry.getKey()).orElseThrow();
            List<CounterpartyDto> cps = dataset.counterparties(entry.getKey());
            for (DocumentDto document : entry.getValue()) {
                if (document.id() < 21_000_000L) {
                    continue;
                }
                statuses.add(document.status().id());
                String number = document.attribute("COMMON_COLUMNS_DOC_NUMBER");
                assertTrue(docNumbers.add(number), "дубль номера документа " + number);
                assertTrue(client.accounts().contains(
                                document.attribute("COMMON_COLUMNS_CUSTOMER_ACCOUNT")),
                        "счёт документа не принадлежит клиенту " + client.id());
                String cpUnp = document.attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER");
                String cpAccount = document.attribute("COMMON_COLUMNS_CONTRAGENT_ACCOUNT");
                assertTrue(cps.stream().anyMatch(cp -> cp.unp().equals(cpUnp)
                                && cp.account().equals(cpAccount)),
                        "контрагент документа не из справочника клиента " + client.id());
            }
        }
        assertEquals(Set.of(17000, 17020, 17040, 17041), statuses, "все статусы документов");

        // Крайние балансы 18/95/110 и крупный остаток.
        List<String> amounts = dataset.allBalances().stream()
                .map(BalanceDto::balance).sorted(Comparator.comparingDouble(Double::parseDouble)).toList();
        assertTrue(amounts.contains("18.00"));
        assertTrue(amounts.contains("95.00"));
        assertTrue(amounts.contains("110.00"));
        assertTrue(amounts.stream().anyMatch(a -> Double.parseDouble(a) >= 1_000_000));
        assertFalse(amounts.isEmpty());
    }
}
