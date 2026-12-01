package com.enerjy.bankService.trace;

/** Источник факта в trace_evidence (§4.3, инварианты 2 и 5). */
public enum FactSource {
    API_FACT,
    USER_INPUT,
    ASSUMPTION,
    LLM_INFERENCE,
    /** Значение получено из NLU-кэша (Wave 5), а не от модели/банка (CACHE_PLAN §6.7). */
    CACHE_HIT
}