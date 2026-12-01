package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** POST /transactions/search (MOCK_BANK_PLAN §4). */
@RestController
@RequiredArgsConstructor
public class TransactionsController {

    private final BankService bank;

    @PostMapping("/transactions/search")
    public Envelope<SearchTransactionsResponse> search(@RequestBody SearchTransactionsRequest request) {
        return bank.search(request);
    }
}