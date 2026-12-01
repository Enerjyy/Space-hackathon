package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.CancelDraftRequest;
import com.enerjy.bankService.bank.CancelDraftResponse;
import com.enerjy.bankService.bank.ConfirmPaymentRequest;
import com.enerjy.bankService.bank.ConfirmPaymentResponse;
import com.enerjy.bankService.bank.CreateDraftRequest;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.PaymentDraftDto;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Платежи: draft.create / draft.confirm / draft.cancel (MOCK_BANK_PLAN §4).
 * confirm принимает заголовок Idempotency-Key (идемпотентность банка).
 */
@RestController
@RequiredArgsConstructor
public class PaymentsController {

    private final BankService bank;

    @PostMapping("/payments/drafts")
    public Envelope<PaymentDraftDto> create(@RequestBody CreateDraftRequest request) {
        return bank.createDraft(request);
    }

    @PostMapping("/payments/drafts/{id}/confirm")
    public Envelope<ConfirmPaymentResponse> confirm(
            @PathVariable("id") String id,
            @RequestBody ConfirmPaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        UUID key = idempotencyKey != null && !idempotencyKey.isBlank()
                ? UUID.fromString(idempotencyKey)
                : UUID.nameUUIDFromBytes(("draft:" + id).getBytes(StandardCharsets.UTF_8));
        return bank.confirmPayment(id, request, key);
    }

    @PostMapping("/payments/drafts/{id}/cancel")
    public Envelope<CancelDraftResponse> cancel(
            @PathVariable("id") String id,
            @RequestBody CancelDraftRequest request) {
        return bank.cancelDraft(id, request);
    }
}