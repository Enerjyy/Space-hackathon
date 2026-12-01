package com.enerjy.bankService.agent.nlu;

import java.util.Locale;

/**
 * Нормализация текста запроса для NLU-кэша (Wave 5, Stage 1; CACHE_PLAN §3).
 *
 * <ul>
 *   <li>{@code normText} — lowercase, без пунктуации, одиночные пробелы
 *       (используется для trigram-сходства, Stage 2);</li>
 *   <li>{@code compact} — {@code normText} без пробелов (точный ключ кэша,
 *       шаги 2–3 каскада).</li>
 * </ul>
 *
 * Нормализация детерминирована и не зависит от модели — это чистый код.
 */
public final class NluNormalizer {

    /** Результат нормализации: {@code normText} (с пробелами) и {@code compact} (без). */
    public record Norm(String normText, String compact) {
    }

    private NluNormalizer() {
    }

    /** Нормализовать свободный текст пользователя. */
    public static Norm normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return new Norm("", "");
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        // Любые символы, кроме букв/цифр (unicode), -> пробел; затем схлопываем пробелы.
        String noPunct = lower.replaceAll("[^\\p{L}\\p{Nd}]+", " ").trim();
        String normText = noPunct.replaceAll("\\s+", " ");
        String compact = normText.replace(" ", "");
        return new Norm(normText, compact);
    }
}