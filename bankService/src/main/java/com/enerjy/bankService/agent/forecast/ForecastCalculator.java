package com.enerjy.bankService.agent.forecast;

import com.enerjy.bankService.bank.BankPort;
import com.enerjy.bankService.bank.Envelope;
import com.enerjy.bankService.bank.ErrorCode;
import com.enerjy.bankService.bank.ErrorDto;
import com.enerjy.bankService.bank.ForecastResponse;
import com.enerjy.bankService.bank.SearchTransactionsRequest;
import com.enerjy.bankService.bank.SearchTransactionsResponse;
import com.enerjy.bankService.bank.TransactionDto;
import lombok.extern.slf4j.Slf4j;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/**
 * Гибридный прогноз (ADR-7, Wave 3): ВСЕ цифры считает код — агрегаты
 * доходов/расходов по неделям, тренд, покрытие данных; пробелы фиксируются
 * детерминированным dataGaps (инвариант 5), а не додумываются.
 * Модель получает только агрегаты и оформляет текст — числа она не выдумывает.
 *
 * Цифры берутся из фактических вызовов BankPort.transactions.search
 * (постранично, весь период окна — логируются в trace_api_call как обычно).
 */
@Slf4j
public class ForecastCalculator {

    /** Результат расчёта: конверт (OK/PARTIAL/EMPTY/UPSTREAM_ERROR) + прогноз + агрегаты. */
    public record Computation(Envelope<ForecastResponse> envelope,
                              List<Aggregates> weekAggregates,
                              String trend) {
    }

    /** Агрегаты одной недели (считает код; идут модели для оформления). */
    public record Aggregates(LocalDate from, LocalDate to,
                             long inflowMinor, long outflowMinor, long netMinor,
                             boolean hasData) {
    }

    /** Размер страницы поиска (максимальный по схеме контракта). */
    private static final int PAGE_SIZE = 100;

    private final BankPort bank;

    public ForecastCalculator(BankPort bank) {
        this.bank = bank;
    }

    /**
     * Рассчитать прогноз по истории транзакций за weeks недель до today.
     * Вызовы поиска выполняются в скоупе шага оркестратора (trace_api_call).
     */
    public Computation compute(String accountId, LocalDate today, int weeks) {
        LocalDate windowStart = today.minusWeeks(weeks)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        Instant windowFrom = windowStart.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant windowTo = today.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1);

        List<TransactionDto> windowTxns = new ArrayList<>();
        String currency = "BYN";
        int page = 0;
        while (true) {
            SearchTransactionsRequest req = new SearchTransactionsRequest(
                    accountId, windowFrom, windowTo, null, null, null, page, PAGE_SIZE);
            Envelope<SearchTransactionsResponse> env = bank.searchTransactions(req);
            if (env.status() == Envelope.Status.UPSTREAM_ERROR) {
                return new Computation(
                        new Envelope<>(Envelope.Status.UPSTREAM_ERROR, null,
                                env.error() != null ? env.error() : new ErrorDto(
                                        ErrorCode.UPSTREAM_500, 500,
                                        "поиск истории не удался", true, null),
                                "calc-" + today, Instant.now()),
                        List.of(), "неизвестен");
            }
            if (env.status() == Envelope.Status.EMPTY || env.payload() == null
                    || env.payload().items().isEmpty()) {
                break;
            }
            windowTxns.addAll(env.payload().items());
            currency = env.payload().items().get(0).currency();
            if (page >= env.payload().totalPages() - 1) {
                break;
            }
            page++;
        }

        List<Aggregates> buckets = new ArrayList<>();
        for (int i = 0; i < weeks; i++) {
            LocalDate from = windowStart.plusWeeks(i);
            // Последняя неделя может заканчиваться до today (today — не понедельник):
            // продлеваем её до today, чтобы транзакции текущего дня не потерялись.
            LocalDate to = i == weeks - 1 ? today : from.plusDays(6);
            Instant fromTs = from.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant toTs = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1);
            long in = 0;
            long out = 0;
            for (TransactionDto t : windowTxns) {
                if (!t.ts().isBefore(fromTs) && !t.ts().isAfter(toTs)) {
                    if (t.direction() == TransactionDto.Direction.IN) {
                        in += t.amountMinor();
                    } else {
                        out += t.amountMinor();
                    }
                }
            }
            buckets.add(new Aggregates(from, to, in, out, in - out, in > 0 || out > 0));
        }

        List<ForecastResponse.DataGap> gaps = new ArrayList<>();
        for (Aggregates w : buckets) {
            if (!w.hasData()) {
                gaps.add(new ForecastResponse.DataGap(
                        "week:" + w.from() + ".." + w.to(),
                        "нет транзакций за период — фиксирую честный пробел, не заполняю догадками",
                        "проверьте выписку за период или расширьте окно прогноза"));
            }
        }
        // Входящий остаток неизвестен: балансы недель — накопленный нетто от начала окна.
        gaps.add(new ForecastResponse.DataGap(
                "openingBalance",
                "балансы недель — накопленный нетто от начала окна, входящий остаток не запрашивался",
                "подтвердите остаток на счёте или предоставьте более длинную историю"));

        long avgNet = buckets.stream().mapToLong(Aggregates::netMinor).sum()
                / Math.max(1, buckets.size());
        int half = Math.max(1, buckets.size() / 2);
        long firstHalf = buckets.stream().limit(half).mapToLong(Aggregates::netMinor).sum() / half;
        long secondHalf = buckets.stream().skip(half).mapToLong(Aggregates::netMinor).sum()
                / Math.max(1, buckets.size() - half);
        String trend = secondHalf > firstHalf ? "рост" : secondHalf < firstHalf ? "снижение" : "ровный";

        List<ForecastResponse.Period> periods = new ArrayList<>();
        long cumulative = 0;
        for (Aggregates w : buckets) {
            cumulative += w.netMinor();
            periods.add(new ForecastResponse.Period(
                    w.from(), w.to(), w.inflowMinor(), w.outflowMinor(), w.netMinor(), cumulative));
        }

        Envelope.Status status = windowTxns.isEmpty()
                ? Envelope.Status.EMPTY
                : gaps.stream().anyMatch(g -> g.field().startsWith("week:"))
                ? Envelope.Status.PARTIAL
                : Envelope.Status.OK;
        ForecastResponse response = new ForecastResponse(accountId, currency, periods,
                List.of(
                        "тренд оценивается сравнением средних нетто-потоков половин окна (rule:trend)",
                        "средний нетто-поток недели: " + avgNet + " минорных единиц (rule:trend)"),
                gaps);
        log.info("Прогноз рассчитан кодом: {} недель, {} транзакций окна, статус {}, тренд {}",
                weeks, windowTxns.size(), status, trend);
        return new Computation(
                new Envelope<>(status, response, null, "calc-" + today,
                        today.atStartOfDay(ZoneOffset.UTC).toInstant()),
                buckets, trend);
    }

    /** Детерминированный текст прогноза: цифры ТОЛЬКО отсюда, модель их не трогает. */
    public String deterministicText(Computation c) {
        ForecastResponse r = c.envelope().payload();
        StringBuilder sb = new StringBuilder(
                "Прогноз денежного потока (цифры посчитаны кодом по данным «банка»):\n");
        for (ForecastResponse.Period p : r.periods()) {
            String line = String.format("• %s..%s: приход %s, расход %s, нетто %s\n",
                    p.periodFrom(), p.periodTo(),
                    money(p.inflowMinor(), r.currency()),
                    money(p.outflowMinor(), r.currency()),
                    money(p.netMinor(), r.currency()));
            sb.append(line);
        }
        sb.append("Тренд (сравнение половин окна): ").append(c.trend()).append(".\n");
        if (c.envelope().status() == Envelope.Status.PARTIAL
                || c.envelope().status() == Envelope.Status.EMPTY) {
            sb.append("Пробелы в данных (фиксирую, не додумываю):\n");
            r.dataGaps().forEach(g -> sb.append("• ").append(g.field()).append(": ")
                    .append(g.reason()).append('\n'));
        }
        return sb.toString();
    }

    /** Деньги в человекочитаемом виде (как в оркестраторе). */
    public static String money(long minor, String currency) {
        long whole = minor / 100;
        long cents = Math.abs(minor % 100);
        StringBuilder digits = new StringBuilder(String.valueOf(whole));
        for (int i = digits.length() - 3; i > 0; i -= 3) {
            digits.insert(i, ' ');
        }
        return digits + "," + String.format("%02d", cents) + " " + currency;
    }
}
