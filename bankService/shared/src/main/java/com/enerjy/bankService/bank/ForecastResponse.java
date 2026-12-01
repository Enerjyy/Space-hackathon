package com.enerjy.bankService.bank;

import java.time.LocalDate;
import java.util.List;

/**
 * Ответ прогноза (§4.2, ADR-7). Цифры считает код; dataGaps — пробелы данных,
 * которые фиксируются, а не додумываются (инвариант 5).
 */
public record ForecastResponse(
        String accountId,
        String currency,
        List<Period> periods,
        List<String> assumptions,
        List<DataGap> dataGaps
) {

    /** Один период прогноза (неделя). */
    public record Period(
            LocalDate periodFrom,
            LocalDate periodTo,
            long inflowMinor,
            long outflowMinor,
            long netMinor,
            long projectedEndBalanceMinor
    ) {
    }

    /** Явно зафиксированный пробел в данных. */
    public record DataGap(String field, String reason, String suggestion) {
    }
}
