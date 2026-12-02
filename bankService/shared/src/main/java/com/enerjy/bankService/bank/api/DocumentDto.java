package com.enerjy.bankService.bank.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Документ клиента (GET/PATCH/sign /api/v1/clients/{id}/documents...).
 * attributes — динамический EAV-массив enumName/value (19 реквизитов PAYDOCBY).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DocumentDto(
        long id,
        String docType,
        List<Attribute> attributes,
        Status status,
        long customerCreatorId,
        Long postClientCreatorId,
        String serviceType,
        @JsonProperty("isFavorite") boolean isFavorite) {

    public record Attribute(String enumName, String value) {
    }

    public record Status(
            int id,
            String name,
            String businessDescription,
            String iconName,
            String statusColor) {
    }

    /** Значение атрибута по enumName (или null). */
    public String attribute(String enumName) {
        if (attributes == null) {
            return null;
        }
        return attributes.stream()
                .filter(a -> enumName.equals(a.enumName()))
                .map(Attribute::value)
                .findFirst()
                .orElse(null);
    }

    public DocumentDto withStatus(Status newStatus) {
        return new DocumentDto(id, docType, attributes, newStatus, customerCreatorId,
                postClientCreatorId, serviceType, isFavorite);
    }

    public DocumentDto withAttributes(List<Attribute> newAttributes, Boolean favorite) {
        return new DocumentDto(id, docType, newAttributes, status, customerCreatorId,
                postClientCreatorId, serviceType, favorite != null ? favorite : isFavorite);
    }
}
