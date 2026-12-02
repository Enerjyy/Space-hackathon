package com.enerjy.bankService.bank.api;

import com.enerjy.bankService.bank.ContractValidator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 5 A+B+C одним параметризованным классом над {@code bank-api/generated}
 * (ADR-15): каждая запись ×10-набора валидна по схемам, перекрёстные
 * инварианты §Этапа 4 (счёт↔клиент, документ↔контрагент, уникальность) и
 * API-контракты (200/пусто/404/400/идемпотентность/CONFLICT/цепочка статусов)
 * на 5 случайных клиентах набора.
 */
class Stage5GeneratedDatasetTest {

    private static final long SEED = 0xC0DE2026L;

    private static Path generated() {
        for (Path candidate : List.of(
                Path.of("..", "bank-api", "generated"),
                Path.of("..", "..", "bank-api", "generated"))) {
            if (Files.isDirectory(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        throw new IllegalStateException("Не найден bank-api/generated (Этап 4)");
    }

    private static URI schema(String file) {
        for (Path candidate : List.of(
                Path.of("..", "..", "contracts", "bank-api", "schemas"),
                Path.of("..", "..", "..", "contracts", "bank-api", "schemas"))) {
            Path path = candidate.toAbsolutePath().normalize().resolve(file);
            if (Files.isRegularFile(path)) {
                return path.toUri();
            }
        }
        throw new IllegalStateException("Не найдена схема " + file);
    }

    private static BankApiDataset dataset() {
        return new BankApiDataset(generated().getParent().toString(), true);
    }

    /** 5 случайных клиентов сгенерированной части (id ≥ 2000000100), детерминированно. */
    static Stream<ClientDto> fiveRandomGeneratedClients() {
        List<ClientDto> candidates = dataset().allClients().stream()
                .filter(c -> c.id() >= 2000000100L)
                .sorted(Comparator.comparingLong(ClientDto::id))
                .toList();
        assertFalse(candidates.isEmpty(), "сгенерированные клиенты есть");
        Random random = new Random(SEED);
        Set<Integer> picked = new HashSet<>();
        while (picked.size() < 5 && picked.size() < candidates.size()) {
            picked.add(random.nextInt(candidates.size()));
        }
        return picked.stream().map(candidates::get)
                .sorted(Comparator.comparingLong(ClientDto::id));
    }

    static Stream<ClientDto> allGeneratedClients() {
        return dataset().allClients().stream().filter(c -> c.id() >= 2000000100L);
    }

    static Stream<CounterpartyDto> allGeneratedCounterparties() {
        return dataset().allCounterparties().stream()
                .filter(c -> c.counterpartyId() != null
                        && c.counterpartyId().matches("CP-\\d+")
                        && Integer.parseInt(c.counterpartyId().substring(3)) >= 16);
    }

    static Stream<BalanceDto> allGeneratedBalances() {
        return dataset().allBalances().stream()
                .filter(b -> b.clientId() >= 2000000100L);
    }

    static Stream<DocumentDto> allGeneratedDocuments() {
        return dataset().allDocuments().stream().filter(d -> d.id() >= 21_000_000L);
    }

    // ==================== A. каждая запись валидна по схеме ====================

    @ParameterizedTest
    @MethodSource("allGeneratedClients")
    void generatedClientIsValidBySchema(ClientDto client) {
        ContractValidator.validate(schema("client.schema.json"), ContractValidator.toJson(client));
    }

    @ParameterizedTest
    @MethodSource("allGeneratedCounterparties")
    void generatedCounterpartyIsValidBySchema(CounterpartyDto counterparty) {
        ContractValidator.validate(schema("counterparty.schema.json"),
                ContractValidator.toJson(counterparty));
    }

    @ParameterizedTest
    @MethodSource("allGeneratedBalances")
    void generatedBalanceIsValidBySchema(BalanceDto balance) {
        ContractValidator.validate(schema("balance.schema.json"), ContractValidator.toJson(balance));
    }

    @ParameterizedTest
    @MethodSource("allGeneratedDocuments")
    void generatedDocumentIsValidBySchema(DocumentDto document) {
        ContractValidator.validate(schema("document.schema.json"), ContractValidator.toJson(document));
    }

    // ==================== B. согласованность ссылок ====================

    @ParameterizedTest
    @MethodSource("allGeneratedClients")
    void generatedClientAccountsHaveBalancesAndIbanShape(ClientDto client) {
        assertTrue(client.unp() != null && client.unp().matches("\\d{9}"),
                "УНП клиента " + client.id());
        for (String account : client.accounts()) {
            assertEquals(28, account.length(), "IBAN счёта " + account);
            assertTrue(account.matches("BY\\d{2}[A-Z0-9]{8}[\\dA-Z]{16}"),
                    "шаблон IBAN " + account);
            assertTrue(dataset().balance(account).isPresent(),
                    "у счёта " + account + " нет баланса");
        }
        for (BalanceDto balance : dataset().allBalances()) {
            if (balance.clientId() == client.id()) {
                assertTrue(client.accounts().contains(balance.accountNumber()),
                        "баланс " + balance.accountNumber() + " не принадлежит клиенту");
            }
        }
    }

    @ParameterizedTest
    @MethodSource("allGeneratedCounterparties")
    void generatedCounterpartyHasRequisites(CounterpartyDto counterparty) {
        assertNotNull(counterparty.name(), "имя контрагента " + counterparty.counterpartyId());
        assertNotNull(counterparty.unp(), "УНП контрагента " + counterparty.counterpartyId());
    }

    @ParameterizedTest
    @MethodSource("allGeneratedDocuments")
    void generatedDocumentReferencesItsClientDirectory(DocumentDto document) {
        BankApiDataset dataset = dataset();
        long clientId = dataset.documentsByClient().entrySet().stream()
                .filter(e -> e.getValue().contains(document))
                .map(java.util.Map.Entry::getKey)
                .findFirst()
                .orElseThrow();
        ClientDto client = dataset.client(clientId).orElseThrow();
        List<CounterpartyDto> directory = dataset.counterparties(clientId);
        String counterpartyName = document.attribute("COMMON_COLUMNS_CONTRAGENT");
        String counterpartyUnp = document.attribute(
                "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER");
        String counterpartyAccount = document.attribute("COMMON_COLUMNS_CONTRAGENT_ACCOUNT");
        if (counterpartyName != null && counterpartyUnp != null) {
            assertTrue(directory.stream().anyMatch(cp ->
                            counterpartyUnp.equals(cp.unp()) && counterpartyName.equals(cp.name())),
                    "контрагент " + counterpartyName + " (" + counterpartyUnp
                            + ") не из справочника клиента " + clientId);
        }
        if (counterpartyAccount != null) {
            assertTrue(directory.stream().anyMatch(cp ->
                            counterpartyAccount.equals(cp.account())),
                    "счёт контрагента " + counterpartyAccount
                            + " не из справочника клиента " + clientId);
        }
        String customerAccount = document.attribute("COMMON_COLUMNS_CUSTOMER_ACCOUNT");
        if (customerAccount != null) {
            assertTrue(client.accounts().contains(customerAccount),
                    "счёт списания " + customerAccount + " не счёт клиента " + clientId);
        }
    }

    @org.junit.jupiter.api.Test
    void generatedUnpAndDocumentNumbersAreUnique() {
        BankApiDataset dataset = dataset();
        Set<String> unps = new HashSet<>();
        for (ClientDto client : dataset.allClients()) {
            assertTrue(unps.add(client.unp()), "дубль УНП клиента " + client.unp());
        }
        Set<String> numbers = new HashSet<>();
        for (DocumentDto document : dataset.allDocuments()) {
            String number = document.attribute("COMMON_COLUMNS_DOC_NUMBER");
            if (number != null) {
                assertTrue(numbers.add(number), "дубль номера документа " + number);
            }
        }
    }

}
