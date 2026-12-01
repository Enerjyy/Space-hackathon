/**
 * Слой локальной LLM (Wave 3, ADR-1/ADR-10): единственная точка вызова модели
 * ({@link com.enerjy.bankService.agent.llm.LlmClient}), шаблоны промптов
 * и конфигурация Ollama. Банковские поля в промпты не попадают —
 * только маски (инвариант 4).
 */
package com.enerjy.bankService.agent.llm;
