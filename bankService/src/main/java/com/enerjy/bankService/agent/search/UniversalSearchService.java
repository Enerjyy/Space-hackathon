package com.enerjy.bankService.agent.search;

import com.enerjy.bankService.bank.api.BankApiError;
import com.enerjy.bankService.bank.api.BankApiPort;
import com.enerjy.bankService.bank.api.BankApiResult;
import com.enerjy.bankService.bank.api.UniversalSearchRequest;
import com.enerjy.bankService.bank.api.UniversalSearchResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Мерж банковского и локального поиска (ADR-17, Этап 2): банк ищет
 * документы/контрагентов/клиентов/счета через {@link BankApiPort#universalSearch},
 * код — черновики платежей/документов в локальной БД; результат мержится,
 * дедуплицируется и обрезается лимитом. Каждая находка знает свой источник
 * ({@link SearchSource}) — на Этапе 3 он уйдёт в FactSource.
 *
 * <p>Модель LLM этот сервис не вызывает и в поиске не участвует (ADR-16/ADR-17).</p>
 */
@Slf4j
@Service
public class UniversalSearchService {

    private final BankApiPort bankApi;
    private final LocalSearchService localSearch;

    public UniversalSearchService(BankApiPort bankApi, LocalSearchService localSearch) {
        this.bankApi = bankApi;
        this.localSearch = localSearch;
    }

    /**
     * @param hits   совпадения (банковские + локальные, ≤ limit)
     * @param error  ошибка банка (null при успехе); локальные находки при ней
     *               всё равно возвращаются — честный отказ только про банк
     */
    public record SearchResult(List<SearchHit> hits, BankApiError error) {

        public boolean bankOk() {
            return error == null;
        }
    }

    /** Поиск по всем типам сущностей с лимитом (1..50). */
    public SearchResult search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return new SearchResult(List.of(), null);
        }
        String q = query.trim();
        int capped = Math.min(Math.max(1, limit), UniversalSearchRequest.MAX_LIMIT);

        BankApiResult<UniversalSearchResponse> bank =
                bankApi.universalSearch(new UniversalSearchRequest(q, null, capped));
        List<SearchHit> hits = new ArrayList<>();
        BankApiError error = null;
        if (bank.isOk() && bank.value() != null && bank.value().matches() != null) {
            for (UniversalSearchResponse.Match match : bank.value().matches()) {
                hits.add(new SearchHit(match.entityType(), match.id(), match.title(),
                        match.fields(), SearchSource.BANK));
            }
        } else if (!bank.isOk()) {
            error = bank.error();
            log.warn("Универсальный поиск: банк вернул ошибку {} ({})", error.code(),
                    error.message());
        }
        hits.addAll(localSearch.search(q, capped));

        // Дедупликация: источник + тип + id; первая находка побеждает.
        Map<String, SearchHit> unique = new LinkedHashMap<>();
        for (SearchHit hit : hits) {
            unique.putIfAbsent(hit.dedupKey(), hit);
        }
        List<SearchHit> merged = unique.values().stream().limit(capped).toList();
        return new SearchResult(merged, error);
    }

    /** Поиск по всем типам сущностей с лимитом по умолчанию (50 — максимум контракта). */
    public SearchResult search(String query) {
        return search(query, UniversalSearchRequest.MAX_LIMIT);
    }
}
