package com.enerjy.bankService.mockbank.api;

/**
 * Ошибка нового API банка: HTTP-код + машинный код + сообщение.
 * Формат тела ошибки собирает {@link BankApiExceptionHandler} (два формата архива).
 */
public class BankApiException extends RuntimeException {

    private final int status;
    private final String code;

    public BankApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static BankApiException notFound(String code, String message) {
        return new BankApiException(404, code, message);
    }

    public static BankApiException badRequest(String code, String message) {
        return new BankApiException(400, code, message);
    }

    public static BankApiException conflict(String code, String message) {
        return new BankApiException(409, code, message);
    }

    public static BankApiException unprocessable(String code, String message) {
        return new BankApiException(422, code, message);
    }
}
