package com.enerjy.bankService.bank.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/** POST /api/v1/clients/{id}/documents/{documentId}/sign. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SignDocumentRequest(
        long signerId,
        Long postClientSignerId,
        String signType,
        String signature,
        String certificateSerial) {
}
