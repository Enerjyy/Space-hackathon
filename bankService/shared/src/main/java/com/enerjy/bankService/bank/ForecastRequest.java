package com.enerjy.bankService.bank;

import java.time.LocalDate;

/** Запрос финансового прогноза (contracts/forecast/get/request.json). */
public record ForecastRequest(String accountId, int horizonDays, LocalDate asOf) {
}
