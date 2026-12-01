/**
 * NLU/Extractor (Wave 3): свободный текст -> IntentRequest. В модель уходит
 * ПОЛНЫЙ текст запроса как есть, без масок (ADR-11); модель только
 * классифицирует и извлекает слоты, решение о действии принимает код
 * оркестратора. Здесь же живёт {@link com.enerjy.bankService.agent.nlu.NluNormalizer}
 * (нормализация текста для кэша, Wave 5 Stage 1).
 */
package com.enerjy.bankService.agent.nlu;