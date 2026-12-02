package com.enerjy.bankService.agent.cache;

import com.enerjy.bankService.agent.Intent;
import com.enerjy.bankService.agent.IntentRequest;
import com.enerjy.bankService.agent.nlu.NluNormalizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * NLU-кэш (Wave 5, Stage 1; CACHE_PLAN §3–§4).
 *
 * <p>Кэшируется ТОЛЬКО результат понимания запроса — {@link IntentRequest}
 * (intent + slots). Исполнение и подтверждение платежа НИКОГДА не кэшируются
 * (инвариант 1). Каскад Stage 1 (шаги 1–3):
 * <ol>
 *   <li>точный {@code compact} в глобальном кэше (без слотов);</li>
 *   <li>точный {@code (user_key, compact)} в кэше пользователя;</li>
 *   <li>иначе — полный разбор моделью (вызывающий код), затем запись по §4.</li>
 * </ol>
 *
 * <p>Правило записи (§4): пустые слоты / OUT_OF_SCOPE / SMALL_TALK -> глобальный;
 * непустые слоты -> кэш пользователя; AMBIGUOUS / низкий confidence / CONFIRM_PAYMENT /
 * управляющие фразы -> НЕ кэшируются.
 */
@Slf4j
@Service
public class NluCache {

    /** Управляющие фразы подтверждения/отмены: не проходят через кэш (инвариант 6). */
    private static final Set<String> CONTROL_PHRASES = Set.of(
            "да", "нет", "yes", "no", "подтверждаю", "подтверди", "отмена", "отменить",
            "отказ", "отказываюсь", "давай", "продолжай", "ок", "хорошо", "конечно");

    private static final TypeReference<Map<String, String>> SLOT_MAP = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final NluCacheProperties props;
    private final ObjectMapper mapper = new ObjectMapper();
    private final double minConfidence;

    public NluCache(JdbcTemplate jdbc, NluCacheProperties props,
                    @Value("${agent.nlu.min-confidence:0.6}") double minConfidence) {
        this.jdbc = jdbc;
        this.props = props;
        this.minConfidence = minConfidence;
    }

    /** Найденная запись кэша. */
    public record Cached(Intent intent, Map<String, String> slots, String level) {
    }

    /**
     * Кандидат из trigram-поиска (Stage 2, шаг 4).
     *
     * @param intent     интент кандидата
     * @param slots      слоты кандидата (у глобального всегда пусто)
     * @param level      {@code user} или {@code global}
     * @param similarity trigram-сходство norm_text с запросом (0..1)
     * @param compact    нормализованный ключ кандидата
     */
    public record Candidate(Intent intent, Map<String, String> slots, String level,
                            double similarity, String compact) {
    }

    // ==================== чтение (шаги 2–3) ====================

    /** Шаг 2: точное совпадение compact в глобальном кэше (без слотов). */
    public Optional<Cached> lookupGlobal(String compact) {
        if (!props.isEnabled() || compact == null || compact.isEmpty()) {
            return Optional.empty();
        }
        List<Cached> rows = jdbc.query(
                "SELECT intent, slots::text AS slots FROM nlu_cache_global "
                        + "WHERE compact = ? AND model_version = ?",
                (rs, n) -> new Cached(Intent.valueOf(rs.getString("intent")),
                        parseSlots(rs.getString("slots")), "global"),
                compact, props.getModelVersion());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        jdbc.update("UPDATE nlu_cache_global SET hit_count = hit_count + 1, updated_at = now() "
                + "WHERE compact = ?", compact);
        return Optional.of(rows.get(0));
    }

    /** Шаг 3: точное совпадение (user_key, compact) в кэше пользователя (с TTL). */
    public Optional<Cached> lookupUser(String userKey, String compact) {
        if (!props.isEnabled() || compact == null || compact.isEmpty()
                || userKey == null || userKey.isBlank()) {
            return Optional.empty();
        }
        List<Cached> rows = jdbc.query(
                "SELECT intent, slots::text AS slots FROM nlu_cache_user "
                        + "WHERE user_key = ? AND compact = ? AND expires_at > now() AND model_version = ?",
                (rs, n) -> new Cached(Intent.valueOf(rs.getString("intent")),
                        parseSlots(rs.getString("slots")), "user"),
                userKey, compact, props.getModelVersion());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        jdbc.update("UPDATE nlu_cache_user SET hit_count = hit_count + 1, updated_at = now() "
                + "WHERE user_key = ? AND compact = ?", userKey, compact);
        return Optional.of(rows.get(0));
    }

    // ==================== fuzzy-кандидаты (шаг 4) ====================

    /**
     * Шаг 4: trigram-поиск top-k кандидатов по {@code norm_text} (pg_trgm).
     * Сначала кэш пользователя (строгий scope, с TTL), затем глобальный безслотовый.
     * Кандидаты с {@code similarity} ниже {@code nlu.cache.similarity-threshold} отбрасываются.
     *
     * @return список кандидатов, отсортированный по убыванию сходства (может быть пустым)
     */
    public List<Candidate> findCandidates(String userKey, String normText) {
        if (!props.isEnabled() || normText == null || normText.isBlank()) {
            return List.of();
        }
        double threshold = props.getSimilarityThreshold();
        int topK = Math.max(1, props.getTopK());
        List<Candidate> result = new java.util.ArrayList<>();

        // 1) кэш пользователя (со слотами)
        if (userKey != null && !userKey.isBlank()) {
            List<Candidate> userRows = jdbc.query(
                    "SELECT intent, slots::text AS slots, compact, "
                            + "similarity(norm_text, ?) AS sim "
                            + "FROM nlu_cache_user "
                            + "WHERE user_key = ? AND expires_at > now() AND model_version = ? "
                            + "AND similarity(norm_text, ?) >= ? "
                            + "ORDER BY sim DESC LIMIT ?",
                    (rs, n) -> new Candidate(Intent.valueOf(rs.getString("intent")),
                            parseSlots(rs.getString("slots")), "user",
                            rs.getDouble("sim"), rs.getString("compact")),
                    normText, userKey, props.getModelVersion(), normText, threshold, topK);
            result.addAll(userRows);
        }

        // 2) глобальный кэш (без слотов)
        List<Candidate> globalRows = jdbc.query(
                "SELECT intent, slots::text AS slots, compact, "
                        + "similarity(norm_text, ?) AS sim "
                        + "FROM nlu_cache_global "
                        + "WHERE model_version = ? "
                        + "AND similarity(norm_text, ?) >= ? "
                        + "ORDER BY sim DESC LIMIT ?",
                (rs, n) -> new Candidate(Intent.valueOf(rs.getString("intent")),
                        parseSlots(rs.getString("slots")), "global",
                        rs.getDouble("sim"), rs.getString("compact")),
                normText, props.getModelVersion(), normText, threshold, topK);
        result.addAll(globalRows);

        result.sort((a, b) -> Double.compare(b.similarity(), a.similarity()));
        return result;
    }

    // ==================== детерминированная валидация слотов (шаг 5) ====================

    /**
     * Шаг 5: детерминированная валидация слотов кандидата по {@code user_entities}.
     * Для каждого заполненного слота-сущности кандидата (контрагент/счёт):
     * <ol>
     *   <li>значение кандидата должно ПРИСУТСТВОВАТЬ в нормализованном тексте запроса
     *       (иначе контрагент/счёт сменился — кандидат не подходит, детерминированный miss);</li>
     *   <li>значение должно быть ИЗВЕСТНО пользователю (есть в {@code user_entities}).</li>
     * </ol>
     * Если все заполненные слоты-сущности прошли обе проверки — кандидат валиден
     * (hit без LLM). Иначе — отклоняется (дальше по каскаду: LLM-валидатор / полный разбор).
     *
     * @param userKey    ключ пользователя
     * @param candidate  кандидат из trigram-поиска
     * @param compact    нормализованный (без пробелов) текст нового запроса
     * @return true, если слоты кандидата совпадают с сущностями пользователя и текстом
     */
    public boolean validateSlots(String userKey, Candidate candidate, String compact) {
        if (candidate == null || candidate.slots() == null || candidate.slots().isEmpty()) {
            return false; // нет слотов для сверки — не детерминированный hit
        }
        if (userKey == null || userKey.isBlank() || compact == null || compact.isBlank()) {
            return false;
        }
        // Слоты-сущности, которые сверяем со справочником и текстом запроса.
        String[] entitySlots = {"recipientUnp", "counterpartyUnp", "accountId"};
        boolean checkedAny = false;
        for (String slot : entitySlots) {
            String value = candidate.slots().get(slot);
            if (value == null || value.isBlank()) {
                continue;
            }
            checkedAny = true;
            String canonical = canonicalize(value);
            // (1) значение кандидата должно присутствовать в тексте запроса
            if (!compact.contains(canonical)) {
                return false; // сущность сменилась -> кандидат не подходит
            }
            // (2) значение должно быть известно пользователю
            Integer matches = jdbc.queryForObject(
                    "SELECT count(*) FROM user_entities "
                            + "WHERE user_key = ? AND entity_type IN ('counterparty','account') "
                            + "AND (canonical_value = ? OR jsonb_exists(synonyms, ?))",
                    Integer.class, userKey, canonical, canonical);
            if (matches == null || matches == 0) {
                return false; // сущность кандидата неизвестна пользователю
            }
        }
        // ADR-17 (Этап 3): варианты поиска едут вместе с кэшированным IntentRequest,
        // но смена поискового текста — детерминированный miss: слот searchQuery
        // кандидата обязан присутствовать в новом запросе (сверки с user_entities
        // не нужно — поисковое слово не сущность, а слово самого текста).
        String searchQuery = candidate.slots().get("searchQuery");
        if (searchQuery != null && !searchQuery.isBlank()) {
            checkedAny = true;
            if (!compact.contains(canonicalize(searchQuery))) {
                return false; // запрос изменился -> варианты переиспользовать нельзя
            }
        }
        return checkedAny; // сверка была и все сущности совпали
    }

    /** Канонизация значения сущности для сверки (без пробелов, нижний регистр). */
    private String canonicalize(String value) {
        return value.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Зафиксировать попадание по fuzzy-кандидату (шаги 4–6): инкремент hit_count
     * в соответствующем уровне и возврат {@link Cached} для выдачи IntentRequest.
     */
    public Cached promoteCandidate(String userKey, Candidate candidate) {
        if ("user".equals(candidate.level())) {
            jdbc.update("UPDATE nlu_cache_user SET hit_count = hit_count + 1, updated_at = now() "
                    + "WHERE user_key = ? AND compact = ?", userKey, candidate.compact());
        } else {
            jdbc.update("UPDATE nlu_cache_global SET hit_count = hit_count + 1, updated_at = now() "
                    + "WHERE compact = ?", candidate.compact());
        }
        return new Cached(candidate.intent(), candidate.slots(), candidate.level());
    }

    /**
     * Зарегистрировать сущности пользователя из результата разбора (для шага 5).
     * Слоты-сущности (recipientUnp/counterpartyUnp/accountId) пишутся в {@code user_entities}
     * как {@code canonical_value} — чтобы последующая детерминированная валидация
     * узнавала контрагента/счёт пользователя.
     */
    public void registerEntities(String userKey, Map<String, String> slots) {
        if (!props.isEnabled() || userKey == null || userKey.isBlank()
                || slots == null || slots.isEmpty()) {
            return;
        }
        registerEntity(userKey, "counterparty", slots.get("recipientUnp"));
        registerEntity(userKey, "counterparty", slots.get("counterpartyUnp"));
        registerEntity(userKey, "account", slots.get("accountId"));
    }

    private void registerEntity(String userKey, String entityType, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String canonical = canonicalize(value);
        jdbc.update("INSERT INTO user_entities (user_key, entity_type, canonical_value, synonyms) "
                        + "VALUES (?, ?, ?, '[]'::jsonb) "
                        + "ON CONFLICT (user_key, entity_type, canonical_value) DO NOTHING",
                userKey, entityType, canonical);
    }

    // ==================== запись (правило §4) ====================

    /**
     * Записать результат полного разбора в нужный уровень по правилу §4.
     * AMBIGUOUS / низкий confidence / управляющие фразы не кэшируются.
     */
    public void storeAfterParse(String userKey, NluNormalizer.Norm norm, IntentRequest request) {
        if (!props.isEnabled() || norm == null || norm.compact().isEmpty()) {
            return;
        }
        Intent intent = request.intent();
        if (intent == Intent.AMBIGUOUS || request.confidence() < minConfidence) {
            return; // не кэшируем неуверенный/неоднозначный разбор (инвариант 5)
        }
        if (intent == Intent.CONFIRM_PAYMENT || intent == Intent.CANCEL_PAYMENT) {
            return; // управляющие команды не кэшируются никогда (инвариант 6)
        }
        if (isControlPhrase(norm.compact())) {
            return;
        }
        boolean emptySlots = request.slots() == null || request.slots().isEmpty();
        if (emptySlots || intent == Intent.OUT_OF_SCOPE || intent == Intent.SMALL_TALK) {
            storeGlobal(norm, intent);
        } else {
            storeUser(userKey, norm, intent, request.slots());
            // Шаг 5 (Stage 2): регистрируем сущности пользователя для детерминированной валидации.
            registerEntities(userKey, request.slots());
        }
    }

    private void storeGlobal(NluNormalizer.Norm norm, Intent intent) {
        jdbc.update("INSERT INTO nlu_cache_global (compact, norm_text, intent, slots, model_version) "
                        + "VALUES (?, ?, ?, '[]'::jsonb, ?) "
                        + "ON CONFLICT (compact) DO UPDATE SET norm_text = excluded.norm_text, "
                        + "intent = excluded.intent, model_version = excluded.model_version, updated_at = now()",
                norm.compact(), norm.normText(), intent.name(), props.getModelVersion());
        log.debug("NLU-кэш: глобальная запись '{}' -> {}", norm.compact(), intent);
    }

    private void storeUser(String userKey, NluNormalizer.Norm norm, Intent intent,
                           Map<String, String> slots) {
        Instant expiresAt = Instant.now().plus(props.getUserTtl());
        jdbc.update("INSERT INTO nlu_cache_user "
                        + "(user_key, compact, norm_text, intent, slots, expires_at, model_version) "
                        + "VALUES (?, ?, ?, ?, ?::jsonb, ?, ?) "
                        + "ON CONFLICT (user_key, compact) DO UPDATE SET norm_text = excluded.norm_text, "
                        + "intent = excluded.intent, slots = excluded.slots, expires_at = excluded.expires_at, "
                        + "model_version = excluded.model_version, updated_at = now()",
                userKey, norm.compact(), norm.normText(), intent.name(),
                mapper.writeValueAsString(slots), Timestamp.from(expiresAt), props.getModelVersion());
        log.debug("NLU-кэш: запись пользователя '{}'/'{}' -> {}", userKey, norm.compact(), intent);
    }

    // ==================== утилиты ====================

    /** Является ли фраза управляющей (подтверждение/отмена) — кэш не применяется. */
    public static boolean isControlPhrase(String compact) {
        return compact != null && CONTROL_PHRASES.contains(compact);
    }

    /** Включён ли LLM-валидатор (Stage 3, шаг 6). */
    public boolean isValidatorEnabled() {
        return props.isValidatorEnabled();
    }

    private Map<String, String> parseSlots(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.trim())) {
            return Map.of();
        }
        try {
            return mapper.readValue(json, SLOT_MAP);
        } catch (Exception e) {
            log.warn("NLU-кэш: не удалось разобрать слоты '{}': {}", json, e.getMessage());
            return Map.of();
        }
    }
}