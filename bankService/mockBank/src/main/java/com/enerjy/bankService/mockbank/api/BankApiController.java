package com.enerjy.bankService.mockbank.api;

import com.enerjy.bankService.bank.api.BalanceDto;
import com.enerjy.bankService.bank.api.ClientDto;
import com.enerjy.bankService.bank.api.CounterpartyDto;
import com.enerjy.bankService.bank.api.CreateDocumentRequest;
import com.enerjy.bankService.bank.api.DocumentDto;
import com.enerjy.bankService.bank.api.DocumentFilter;
import com.enerjy.bankService.bank.api.DocumentIdResponse;
import com.enerjy.bankService.bank.api.PatchDocumentRequest;
import com.enerjy.bankService.bank.api.SignDocumentRequest;
import com.enerjy.bankService.bank.api.UniversalSearchRequest;
import com.enerjy.bankService.bank.api.UniversalSearchResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * Новый API банка из архива (ADR-12):
 * <pre>
 * GET   /api/v1/clients/{id}
 * GET   /api/v1/clients/{id}/counterparties?unp=&name=
 * GET   /api/v1/accounts/{accountNumber}/balance
 * GET   /api/v1/clients/{id}/documents?docType=&statusId=&dateFrom=&dateTo=&isFavorite=&limit=&offset=
 * POST  /api/v1/clients/{id}/documents                 (X-Idempotency-Key, 201 + Location)
 * PATCH /api/v1/clients/{id}/documents/{documentId}
 * POST  /api/v1/clients/{id}/documents/{documentId}/sign (X-Idempotency-Key)
 * </pre>
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class BankApiController {

    private final BankApiService service;

    @GetMapping("/clients/{id}")
    public ClientDto client(@PathVariable("id") long id) {
        return service.getClient(id);
    }

    @GetMapping("/clients/{id}/counterparties")
    public List<CounterpartyDto> counterparties(
            @PathVariable("id") long id,
            @RequestParam(value = "unp", required = false) String unp,
            @RequestParam(value = "name", required = false) String name) {
        return service.getCounterparties(id, unp, name);
    }

    @GetMapping("/accounts/{accountNumber}/balance")
    public BalanceDto balance(@PathVariable("accountNumber") String accountNumber) {
        return service.getBalance(accountNumber);
    }

    @GetMapping("/clients/{id}/documents")
    public List<DocumentDto> documents(
            @PathVariable("id") long id,
            @RequestParam(value = "docType", required = false) String docType,
            @RequestParam(value = "statusId", required = false) Integer statusId,
            @RequestParam(value = "dateFrom", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(value = "dateTo", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(value = "isFavorite", required = false) Boolean isFavorite,
            @RequestParam(value = "limit", defaultValue = "20") int limit,
            @RequestParam(value = "offset", defaultValue = "0") int offset) {
        return service.getDocuments(id, new DocumentFilter(docType, statusId, dateFrom, dateTo,
                isFavorite, limit, offset));
    }

    @PostMapping("/clients/{id}/documents")
    public ResponseEntity<DocumentIdResponse> create(
            @PathVariable("id") long id,
            @RequestBody CreateDocumentRequest request,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String idempotencyKey) {
        DocumentIdResponse response = service.createDocument(id, request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header("Location", "/api/v1/clients/" + id + "/documents/" + response.id())
                .body(response);
    }

    @PatchMapping("/clients/{id}/documents/{documentId}")
    public DocumentDto patch(
            @PathVariable("id") long id,
            @PathVariable("documentId") long documentId,
            @RequestBody PatchDocumentRequest request) {
        return service.patchDocument(id, documentId, request);
    }

    @PostMapping("/clients/{id}/documents/{documentId}/sign")
    public DocumentDto sign(
            @PathVariable("id") long id,
            @PathVariable("documentId") long documentId,
            @RequestBody SignDocumentRequest request,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String idempotencyKey) {
        return service.signDocument(id, documentId, request, idempotencyKey);
    }

    /**
     * Нечёткий поиск по неполному запросу (ADR-17): ILIKE '%…%' в SQL по
     * документам (включая значения JSONB attributes), контрагентам, клиентам,
     * счетам. Пустой q → 400 в формате архива.
     */
    @PostMapping("/search")
    public UniversalSearchResponse search(@RequestBody UniversalSearchRequest request) {
        return service.search(request);
    }
}
