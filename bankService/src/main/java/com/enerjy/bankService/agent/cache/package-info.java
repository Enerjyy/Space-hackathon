/**
 * NLU-кэш (Wave 5, Stage 0–4; docs/CACHE_PLAN.md).
 *
 * <p>Кэшируется ТОЛЬКО результат понимания запроса (intent + slots). Исполнение
 * и подтверждение платежа не кэшируются никогда (CACHE_PLAN §1, §6).
 *
 * <ul>
 *   <li>{@link com.enerjy.bankService.agent.cache.NluCache} — каскад чтения
 *       (точный global/user, trigram-кандидаты, детерминированная валидация слотов
 *       по {@code user_entities}) и запись по правилу §4 (upsert, без дублей);</li>
 *   <li>{@link com.enerjy.bankService.agent.cache.NluValidator} — LLM-валидатор
 *       (шаг 6): REUSE(k)/DIFFERENT/UNSURE, безопасный fallback на полный разбор;</li>
 *   <li>{@link com.enerjy.bankService.agent.cache.CacheMetrics} — метрики
 *       {@code cache_hit_rate} / {@code llm_calls_saved} (CACHE_PLAN §7).</li>
 * </ul>
 */
package com.enerjy.bankService.agent.cache;