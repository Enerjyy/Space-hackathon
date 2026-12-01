package com.enerjy.bankService.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Доступ к chat_session / chat_message (§5.1). JdbcTemplate: PG enum'ы
 * и JSONB схема держит сама (ADR-4), Hibernate только валидирует.
 */
@Slf4j
@Service
public class SessionRepository {

    private final JdbcTemplate jdbc;

    public SessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Снимок состояния сессии для автомата. */
    public record SessionSnapshot(UUID id, SessionState state, String lastIntent,
                                  String pendingQuestion, String pendingStep) {
    }

    public UUID getOrCreate(String channel, String externalChatId) {
        jdbc.update("INSERT INTO chat_session (id, channel, external_chat_id) VALUES (?, ?, ?) "
                        + "ON CONFLICT (channel, external_chat_id) DO NOTHING",
                UUID.randomUUID(), channel, externalChatId);
        return jdbc.queryForObject("SELECT id FROM chat_session WHERE channel = ? AND external_chat_id = ?",
                UUID.class, channel, externalChatId);
    }

    public Optional<SessionSnapshot> find(UUID sessionId) {
        List<SessionSnapshot> rows = jdbc.query(
                "SELECT id, state, last_intent, pending_question, pending_step FROM chat_session WHERE id = ?",
                (rs, n) -> new SessionSnapshot(
                        rs.getObject("id", UUID.class),
                        SessionState.valueOf(rs.getString("state")),
                        rs.getString("last_intent"),
                        rs.getString("pending_question"),
                        rs.getString("pending_step")),
                sessionId);
        return rows.stream().findFirst();
    }

    public void update(UUID sessionId, SessionState state, String lastIntent,
                       String pendingQuestion, String pendingStep) {
        jdbc.update("UPDATE chat_session SET state = ?::session_state, last_intent = ?, "
                        + "pending_question = ?, pending_step = ?, updated_at = now() WHERE id = ?",
                state.name(), lastIntent, pendingQuestion, pendingStep, sessionId);
    }

    /** Сообщение в истории. @return id строки (доказательство явного «да» — user_message_id). */
    public long addMessage(UUID sessionId, String role, String content, Long stepId) {
        Long id = jdbc.queryForObject(
                "INSERT INTO chat_message (session_id, role, content, step_id) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, sessionId, role, content, stepId);
        return id == null ? -1 : id;
    }
}
