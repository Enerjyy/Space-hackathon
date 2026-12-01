package com.enerjy.bankService.agent.cache;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Метрики NLU-кэша для демо/наблюдаемости (CACHE_PLAN §7).
 * {@code GET /api/admin/cache/metrics} — текущий снапшот; попутно пишет его в лог.
 */
@RestController
@RequestMapping("/api/admin/cache")
@RequiredArgsConstructor
public class CacheMetricsController {

    private final CacheMetrics metrics;

    @GetMapping("/metrics")
    public Map<String, Object> metrics() {
        metrics.snapshotLog();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalRequests", metrics.totalRequests());
        out.put("hits", metrics.hits());
        out.put("cacheHitRate", metrics.cacheHitRate());
        out.put("llmCallsSaved", metrics.llmCallsSaved());
        return out;
    }
}