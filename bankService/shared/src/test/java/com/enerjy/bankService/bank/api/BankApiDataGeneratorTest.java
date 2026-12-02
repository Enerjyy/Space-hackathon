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
        // IBAN BYxxBPSB3012…, ровно 28 символов; счёт принадлежит одному клиенту (в генерации).
        Set<String> accounts = new HashSet<>();
        for (ClientDto client : dataset.allClients()) {
            for (String account : client.accounts()) {
                assertTrue(account.matches("BY\\d{2}BPSB3012\\d{16}"),
                        "шаблон IBAN " + account);
                assertEquals(28, account.length(), "IBAN " + account);
                accounts.add(account);
            }
        }
        Set<String> generatedAccounts = new HashSet<>();
        for (BalanceDto balance : dataset.allBalances()) {
            assertTrue(balance.accountNumber().matches("BY\\d{2}BPSB3012\\d{16}")
                            || balance.accountNumber().startsWith("BY"),
                    "шаблон IBAN баланса " + balance.accountNumber());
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

    /** Добор неровностей Этапа 1 (ADR-15): 22/24/33/34 достроены единообразно. */
    @Test
    void completesStage1Irregularities(@TempDir Path temp) throws IOException {
        Path root = prepare(temp.resolve("first"));
        BankApiDataGenerator.generate(root);
        BankApiDataset dataset = new BankApiDataset(root.toString());

        // 2000000022: счёт BY66… из «Клиенты список» получил баланс.
        ClientDto c22 = dataset.client(2000000022L).orElseThrow();
        for (String account : c22.accounts()) {
            assertTrue(dataset.balance(account).isPresent(), "нет баланса у " + account);
        }

        // 2000000024: счёт + заполненный тип (было accounts=[], type.id=null).
        ClientDto c24 = dataset.client(2000000024L).orElseThrow();
        assertFalse(c24.accounts().isEmpty(), "2000000024 без счетов");
        assertEquals(Integer.valueOf(2), c24.type().id(), "type.id не добран");
        assertTrue(dataset.balance(c24.accounts().get(0)).isPresent());

        // 2000000033: контрагенты и документы появились (в fixtures их нет).
        ClientDto c33 = dataset.client(2000000033L).orElseThrow();
        assertTrue(dataset.counterparties(c33.id()).size() >= 2, "2000000033 без контрагентов");
        assertFalse(dataset.documents(c33.id()).isEmpty(), "2000000033 без документов");
        for (DocumentDto document : dataset.documents(c33.id())) {
            String cpUnp = document.attribute("COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER");
            assertTrue(dataset.counterparties(c33.id()).stream()
                            .anyMatch(cp -> cp.unp().equals(cpUnp)),
                    "контрагент документа 2000000033 не из его справочника");
        }

        // 2000000034: счёт + филиал (было accounts=[], branch.bic=null).
        ClientDto c34 = dataset.client(2000000034L).orElseThrow();
        assertFalse(c34.accounts().isEmpty(), "2000000034 без счетов");
        assertEquals("BPSBBY2X", c34.branch().bic(), "branch.bic не добран");
        assertTrue(dataset.balance(c34.accounts().get(0)).isPresent());
    }
}
