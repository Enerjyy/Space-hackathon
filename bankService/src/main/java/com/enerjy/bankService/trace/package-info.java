/**
 * Аудит и объяснимость: {@code TraceService} пишет каждый шаг в таблицы
 * trace_* (схема §5.3), {@code Explainer} собирает ответ «почему?»
 * детерминированно из trace_evidence (ADR-7, инвариант 5).
 */
package com.enerjy.bankService.trace;
