package com.enerjy.bankService.agent;

import com.enerjy.bankService.agent.search.SearchHit;
import com.enerjy.bankService.agent.search.SearchSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Хранение предложенных вариантов нечёткого поиска (ADR-17, Этап 3).
 * Несколько совпадений FIND_ANYTHING сохраняются пакетом {@code search_offer}
 * (с полями находки — они нужны для ответа после выбора);
 * {@code chat_session.pending_step = 'search.pick:<batch_id>'} ждёт выбор
 * пользователя (по аналогии с {@code document.sign:<draftId>:<confirmationId>}).
 * TTL выбора закрывает обычный {@link ConfirmationSweepJob} (ADR-6).
 */
@Slf4j
@Service
public class SearchOfferRepository {

    private final JdbcTemplate jdbc;

    public SearchOfferRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Сохранить пакет совпадений (нумерация с 1, с полями находки).
     * @return id пакета для pending_step
     */
    public UUID insertBatch(UUID sessionId, List<SearchHit> hits) {
        UUID batchId = UUID.randomUUID();
        int seq = 0;
        for (SearchHit hit : hits) {
            seq++;
            jdbc.update("INSERT INTO search_offer (batch_id, session_id, seq, entity_type, "
                            + "entity_id, source, title, fields) VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)",
                    batchId, sessionId, seq, hit.entityType(), hit.id(),
                    hit.source().name(), hit.title(), Json.write(hit.fields()));
        }
        return batchId;
    }

    /** Все совпадения пакета по порядку (seq с 1). */
    public List<SearchHit> findBatch(UUID batchId) {
        return jdbc.query("SELECT entity_type, entity_id, source, title, fields "
                        + "FROM search_offer WHERE batch_id = ? ORDER BY seq",
                SearchOfferRepository::readHit, batchId);
    }

    /** Одно совпадение пакета по номеру (seq с 1). */
    public Optional<SearchHit> findOffer(UUID batchId, int seq) {
        List<SearchHit> rows = jdbc.query(
                "SELECT entity_type, entity_id, source, title, fields FROM search_offer "
                        + "WHERE batch_id = ? AND seq = ?",
                SearchOfferRepository::readHit, batchId, seq);
        return rows.stream().findFirst();
    }

    /** Момент создания пакета (для TTL выбора); null — пакет не найден. */
    public Instant batchCreatedAt(UUID batchId) {
        List<Instant> rows = jdbc.query(
                "SELECT MIN(created_at) AS created_at FROM search_offer WHERE batch_id = ?",
                (rs, n) -> {
                    Timestamp ts = rs.getTimestamp("created_at");
                    return ts == null ? null : ts.toInstant();
                }, batchId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * TTL-свип (ADR-6): сбросить сессии, чей pending_step — search.pick по пакету
     * старше cutoff. @return число сброшенных сессий.
     */
    public int sweepExpiredPicks(Instant cutoff) {
        return jdbc.update("""
                UPDATE chat_session s
                SET state = 'AWAITING_INTENT'::session_state, pending_question = NULL,
                    pending_step = NULL, updated_at = now()
                WHERE s.pending_step LIKE 'search.pick:%'
                  AND EXISTS (
                    SELECT 1 FROM search_offer o
                    WHERE o.batch_id = substring(s.pending_step from 13)::uuid
                      AND o.created_at < ?)
                """, Timestamp.from(cutoff));
    }

    // ==================== helpers ====================

    private static SearchHit readHit(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new SearchHit(rs.getString("entity_type"), rs.getString("entity_id"),
                rs.getString("title"), Json.read(rs.getString("fields")),
                SearchSource.valueOf(rs.getString("source")));
    }

    /** JSONB-сериализация полей находки без внешних зависимостей (tools.jackson). */
    private static final class Json {
        private static final tools.jackson.databind.ObjectMapper MAPPER =
                new tools.jackson.databind.ObjectMapper();

        static String write(Map<String, String> fields) {
            try {
                return MAPPER.writeValueAsString(fields == null ? Map.of() : fields);
            } catch (Exception e) {
                return "{}";
            }
        }

        static Map<String, String> read(String json) {
            if (json == null || json.isBlank()) {
                return Map.of();
            }
            try {
                Map<String, Object> raw = MAPPER.readValue(json,
                        new tools.jackson.core.type.TypeReference<Map<String, Object>>() {
                        });
                Map<String, String> result = new LinkedHashMap<>();
                raw.forEach((k, v) -> result.put(k, v == null ? null : String.valueOf(v)));
                return result;
            } catch (Exception e) {
                return Map.of();
            }
        }
    }
}
