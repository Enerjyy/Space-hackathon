package com.enerjy.bankService.bank;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Общий конверт ответа BankPort (§4.1 карты задачи).
 * status=OK/PARTIAL — обязателен payload; UPSTREAM_ERROR — обязателен error.
 * NON_NULL: пустые error/payload не сериализуются (схемы с additionalProperties=false).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Envelope<T>(Status status, T payload, ErrorDto error, String requestId, java.time.Instant ts) {

    public enum Status {
        OK, EMPTY, UPSTREAM_ERROR, PARTIAL
    }
}
