package com.enerjy.bankService.agent;

import com.enerjy.bankService.agent.forecast.ForecastCalculator;
import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.MockBankAdapter;
import com.enerjy.bankService.bank.MockProperties;
import com.enerjy.bankService.bank.SyntheticDataGenerator;
import com.enerjy.bankService.bank.TransactionDto;
import com.enerjy.bankService.testsupport.EmbeddedPostgresBase;
import com.enerjy.bankService.trace.TraceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 3, гибридный прогноз (ADR-7): цифры считает код. Проверяем:
 * агрегаты недель совпадают с данными генератора, dataGaps честно
 * фиксируют недели без данных, статус конверта OK/PARTIAL/EMPTY корректен.
 */
class ForecastHybridDbTest extends EmbeddedPostgresBase {

    private static JdbcTemplate jdbc;
    private MockBankAdapter bank;
    private TraceService trace;
    private ForecastCalculator calculator;
    private UUID sessionId;

    @BeforeEach
    void setUp() {
        if (jdbc == null) {
            jdbc = jdbc();
        }
        trace = new TraceService(jdbc);
        sessionId = UUID.randomUUID();
        jdbc.update("INSERT INTO chat_session (id, channel, external_chat_id, state) "
                + "VALUES (?, 'telegram', ?, 'IDLE')", sessionId, "forecast-" + sessionId);
        bank = new MockBankAdapter(new MockProperties(), trace, new Contracts(
                Path.of("..", "contracts").toAbsolutePath().normalize().toString()));
        calculator = new ForecastCalculator(bank);
    }

    @Test
    void aggregatesMatchUnderlyingTransactions() {
        LocalDate today = LocalDate.of(2026, 10, 28);
        long step = trace.startStep(sessionId, Intent.FORECAST.name(), "forecast.compute");
        ForecastCalculator.Computation c;
        try (var scope = trace.openStep(step)) {
            c = calculator.compute(SyntheticDataGenerator.ACCOUNT_ID, today, 8);
        }
        trace.finishStep(step, com.enerjy.bankService.trace.StepStatus.DONE);

        assertEquals(8, c.envelope().payload().periods().size());
        assertEquals(8, c.weekAggregates().size());

        // Эталон: сумма по окну напрямую из генератора (тот же детерминированный seed).
        LocalDate windowStart = today.minusWeeks(8)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        var from = windowStart.atStartOfDay(ZoneOffset.UTC).toInstant();
        var to = today.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1);
        List<TransactionDto> all = new SyntheticDataGenerator().allTransactions();
        long expectedIn = all.stream()
                .filter(t -> !t.ts().isBefore(from) && !t.ts().isAfter(to))
                .filter(t -> t.direction() == TransactionDto.Direction.IN)
                .mapToLong(TransactionDto::amountMinor).sum();
        long expectedOut = all.stream()
                .filter(t -> !t.ts().isBefore(from) && !t.ts().isAfter(to))
                .filter(t -> t.direction() == TransactionDto.Direction.OUT)
                .mapToLong(TransactionDto::amountMinor).sum();
        long actualIn = c.weekAggregates().stream()
                .mapToLong(ForecastCalculator.Aggregates::inflowMinor).sum();
        long actualOut = c.weekAggregates().stream()
                .mapToLong(ForecastCalculator.Aggregates::outflowMinor).sum();
        assertEquals(expectedIn, actualIn, "приход окна считает код из фактических данных");
        assertEquals(expectedOut, actualOut, "расход окна считает код из фактических данных");

        // openingBalance — честный пробел, не додуманный
        assertTrue(c.envelope().payload().dataGaps().stream()
                .anyMatch(g -> "openingBalance".equals(g.field())));
        // статус согласован с покрытием
        boolean hasEmptyWeek = c.weekAggregates().stream().anyMatch(w -> !w.hasData());
        if (hasEmptyWeek) {
            assertEquals(Envelope.Status.PARTIAL, c.envelope().status());
        } else {
            assertEquals(Envelope.Status.OK, c.envelope().status());
        }
    }

    @Test
    void deterministicTextContainsNumbersButNoInventedData() {
        LocalDate today = LocalDate.of(2026, 10, 28);
        long step = trace.startStep(sessionId, Intent.FORECAST.name(), "forecast.compute");
        ForecastCalculator.Computation c;
        try (var scope = trace.openStep(step)) {
            c = calculator.compute(SyntheticDataGenerator.ACCOUNT_ID, today, 8);
        }
        trace.finishStep(step, com.enerjy.bankService.trace.StepStatus.DONE);
        String text = calculator.deterministicText(c);
        assertTrue(text.contains("Тренд"));
        assertTrue(text.contains("приход"));
        assertFalse(text.contains("???"), "никаких выдуманных значений в тексте");
    }
}
