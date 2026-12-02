package com.enerjy.bankService.bank.api;

import com.enerjy.bankService.testsupport.InMemoryBankApiAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Этап 5C (ADR-12): API-контракты поверх ×10-набора — 200/пусто/404/400,
 * идемпотентность, CONFLICT и цепочка статусов (Черновик → Принят банком →
 * Исполнен) на 5 случайных клиентах bank-api/generated.
 */
class Stage5ApiContractsTest {

    private static final long SEED = 0xC0DE2026L;

    private static BankApiDataset dataset() {
        return new BankApiDataset("../bank-api".toString(), true);
    }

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

    @ParameterizedTest
    @MethodSource("fiveRandomGeneratedClients")
    void apiContractsOnGeneratedClient(ClientDto client) {
        InMemoryBankApiAdapter bank = new InMemoryBankApiAdapter(dataset());

        // 200: клиент, контрагенты, баланс, документы.
        assertEquals(client.id(), bank.getClient(client.id()).value().id());
        assertEquals(dataset().counterparties(client.id()).size(),
                bank.getCounterparties(client.id(), null, null).value().size());
        for (String account : client.accounts()) {
            assertEquals(dataset().balance(account).orElseThrow().balance(),
                    bank.getBalance(account).value().balance());
        }
        DocumentFilter filter = new DocumentFilter(null, null, null, null, null, 100, 0);
        assertEquals(dataset().documents(client.id(), filter).size(),
                bank.getDocuments(client.id(), filter).value().size());

        // 404: неизвестный клиент/счёт/документ.
        assertEquals(404, bank.getClient(999999999L).error().httpStatus());
        assertEquals(404, bank.getCounterparties(999999999L, null, null).error().httpStatus());
        assertEquals(404, bank.getBalance("BY00BPSB30120000000000000000").error().httpStatus());
        assertEquals(404, bank.getDocuments(999999999L, filter).error().httpStatus());

        // 400: неизвестный тип документа.
        CreateDocumentRequest badType = new CreateDocumentRequest("NOTATYPE", "MOBILE_CLIENT",
                30700047L);
        assertEquals(400, bank.createDocument(client.id(), badType, "key-bad-type-" + client.id())
                .error().httpStatus());

        // Цепочка статусов: создание (201) → черновик → patch → sign → Исполнен.
        CreateDocumentRequest create = new CreateDocumentRequest("PAYDOCBY", "MOBILE_CLIENT",
                30700047L);
        BankApiResult<DocumentIdResponse> first =
                bank.createDocument(client.id(), create, "key-chain-" + client.id());
        assertEquals(201, first.httpStatus());
        long documentId = first.value().id();

        // Идемпотентность: тот же ключ → тот же документ, без второго объекта.
        BankApiResult<DocumentIdResponse> repeated =
                bank.createDocument(client.id(), create, "key-chain-" + client.id());
        assertEquals(201, repeated.httpStatus());
        assertEquals(documentId, repeated.value().id());

        List<DocumentDto.Attribute> attributes = new ArrayList<>(List.of(
                new DocumentDto.Attribute("COMMON_COLUMNS_DOC_DATE", "01.12.2026"),
                new DocumentDto.Attribute("COMMON_COLUMNS_DOC_NUMBER", "STAGE5-" + client.id()),
                new DocumentDto.Attribute("COMMON_COLUMNS_CUSTOMER_UNP", client.unp()),
                new DocumentDto.Attribute("COMMON_COLUMNS_CUSTOMER_ACCOUNT",
                        client.accounts().get(0)),
                new DocumentDto.Attribute("COMMON_COLUMNS_AMOUNT", "123.45"),
                new DocumentDto.Attribute("PAYMENT_PURPOSE", "Оплата по договору № 5")));
        CounterpartyDto cp = dataset().counterparties(client.id()).get(0);
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT", cp.name()));
        attributes.add(new DocumentDto.Attribute(
                "COMMON_COLUMNS_CONTRAGENT_IDENTIFICATION_NUMBER", cp.unp()));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT_ACCOUNT",
                cp.account()));
        attributes.add(new DocumentDto.Attribute("COMMON_COLUMNS_CONTRAGENT_BANK_BIC", cp.bic()));

        assertEquals(200, bank.patchDocument(client.id(), documentId,
                new PatchDocumentRequest(null, attributes)).httpStatus());

        SignDocumentRequest sign = new SignDocumentRequest(30700047L, null, "GOS_ECP",
                "c2lnbg==", null);
        DocumentDto signed = bank.signDocument(client.id(), documentId, sign,
                "key-sign-" + client.id()).value();
        assertEquals(17041, signed.status().id(), "после sign — Исполнен");

        // CONFLICT: повторный sign исполненного и patch исполненного.
        assertEquals(409, bank.signDocument(client.id(), documentId, sign,
                "key-sign2-" + client.id()).error().httpStatus());
        assertEquals(409, bank.patchDocument(client.id(), documentId,
                new PatchDocumentRequest(true, null)).error().httpStatus());

        // Созданный документ виден в списке.
        assertTrue(bank.getDocuments(client.id(), filter).value().stream()
                .anyMatch(d -> d.id() == documentId));
    }

    @Test
    void emptyListIsTwoHundredWithEmptyBody() {
        InMemoryBankApiAdapter bank = new InMemoryBankApiAdapter(dataset());
        BankApiDataset dataset = dataset();
        ClientDto empty = dataset.allClients().stream()
                .filter(c -> dataset.documents(c.id()).isEmpty())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("нет клиента без документов"));
        DocumentFilter filter = new DocumentFilter(null, null, null, null, null, 20, 0);
        BankApiResult<List<DocumentDto>> result = bank.getDocuments(empty.id(), filter);
        assertEquals(200, result.httpStatus());
        assertTrue(result.value().isEmpty(), "пустой список документов");
    }
}
