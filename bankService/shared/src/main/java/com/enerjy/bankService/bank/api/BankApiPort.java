package com.enerjy.bankService.bank.api;

import java.util.List;

/**
 * Порт нового API банка (архив): клиенты/контрагенты/балансы/документы.
 *
 * <p>Старый {@code BankPort} (транзакции/платежи/прогноз) сохранён рядом (ADR-12).
 * Ошибки не бросаются: {@link BankApiResult} несёт значение или {@link BankApiError};
 * политику ретраев держит оркестратор. Модель LLM этот порт не вызывает (ADR-16).</p>
 */
public interface BankApiPort {

    /** Ключи операций для trace_api_call и per-operation режимов мока. */
    String OP_CLIENT_GET = "bankapi.clients.get";
    String OP_COUNTERPARTIES = "bankapi.counterparties.list";
    String OP_BALANCE = "bankapi.balance.get";
    String OP_DOCUMENTS = "bankapi.documents.list";
    String OP_DOCUMENT_CREATE = "bankapi.documents.create";
    String OP_DOCUMENT_PATCH = "bankapi.documents.patch";
    String OP_DOCUMENT_SIGN = "bankapi.documents.sign";
    String OP_UNIVERSAL_SEARCH = "bankapi.search.universal";

    BankApiResult<ClientDto> getClient(long clientId);

    BankApiResult<List<CounterpartyDto>> getCounterparties(long clientId, String unp, String name);

    BankApiResult<BalanceDto> getBalance(String accountNumber);

    BankApiResult<List<DocumentDto>> getDocuments(long clientId, DocumentFilter filter);

    BankApiResult<DocumentIdResponse> createDocument(long clientId, CreateDocumentRequest request,
                                                     String idempotencyKey);

    BankApiResult<DocumentDto> patchDocument(long clientId, long documentId, PatchDocumentRequest request);

    BankApiResult<DocumentDto> signDocument(long clientId, long documentId, SignDocumentRequest request,
                                            String idempotencyKey);

    /** Нечёткий поиск банка по неполному запросу (ADR-17): документы, контрагенты, клиенты, счета. */
    BankApiResult<UniversalSearchResponse> universalSearch(UniversalSearchRequest request);
}
