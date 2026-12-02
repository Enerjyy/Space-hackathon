package com.enerjy.bankService.bank.api;

/**
 * Ошибка нового API банка (архив): приводим оба формата архива
 * (плоский {timestamp,status,error,message,path} и балансный
 * {timestamp,requestId,error:{code,message}}) к одному виду.
 *
 * @param httpStatus HTTP-код (400/403/404/409/422/500/502/504)
 * @param code       машинный код (ACCOUNT_NOT_FOUND, CONFLICT, ...)
 * @param message    человекочитаемое сообщение (для ответа пользователю)
 * @param retryable  имеет ли смысл повторить вызов (5xx/сеть)
 */
public record BankApiError(int httpStatus, String code, String message, boolean retryable) {

    public static BankApiError of(int httpStatus, String code, String message) {
        boolean retryable = httpStatus >= 500;
        return new BankApiError(httpStatus, code, message, retryable);
    }
}
