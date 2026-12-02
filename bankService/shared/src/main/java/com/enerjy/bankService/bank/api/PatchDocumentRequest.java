package com.enerjy.bankService.bank.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** PATCH /api/v1/clients/{id}/documents/{documentId} — частичное обновление атрибутов. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PatchDocumentRequest(
        @JsonProperty("isFavorite") Boolean isFavorite,
        List<DocumentDto.Attribute> attributes) {
}
