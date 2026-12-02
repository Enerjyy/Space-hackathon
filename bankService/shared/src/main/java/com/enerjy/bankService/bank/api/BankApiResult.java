package com.enerjy.bankService.bank.api;

/**
 * Результат вызова нового API банка: значение или ошибка (без исключений на границе).
 * Политику ретраев держит оркестратор — как и для старого {@code Envelope}.
 */
public record BankApiResult<T>(T value, BankApiError error, int httpStatus) {

    public static <T> BankApiResult<T> ok(T value) {
        return new BankApiResult<>(value, null, 200);
    }

    public static <T> BankApiResult<T> created(T value) {
        return new BankApiResult<>(value, null, 201);
    }

    public static <T> BankApiResult<T> error(int httpStatus, String code, String message) {
        return new BankApiResult<>(null, BankApiError.of(httpStatus, code, message), httpStatus);
    }

    public boolean isOk() {
        return error == null;
    }

    public boolean retryable() {
        return error != null && error.retryable();
    }
}
