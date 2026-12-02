package com.enerjy.bankService.bank.api;

/** POST /api/v1/clients/{id}/documents — только метаданные инициатора и тип. */
public record CreateDocumentRequest(String docType, String serviceType, long customerCreatorId) {
}
