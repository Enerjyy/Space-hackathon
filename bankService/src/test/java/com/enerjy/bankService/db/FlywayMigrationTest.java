package com.enerjy.bankService.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 1: миграции поднимаются на чистой БД, схема §5 соответствует контракту.
 * Гоняется настоящий Flyway — тот же код, что и в проде.
 * Локально без Docker тест пропускается (disabledWithoutDocker); в CI выполняется.
 */
@Testcontainers(disabledWithoutDocker = true)
class FlywayMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void migrationAppliesOnCleanDatabase() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load();

        // Чистая БД: V1 применяется без ошибок
        flyway.migrate();

        // Все таблицы §5 существуют
        try (Connection c = POSTGRES.createConnection("")) {
            for (String table : List.of("chat_session", "chat_message", "payment_draft",
                    "payment_confirmation", "trace_step", "trace_api_call", "trace_evidence")) {
                assertTrue(tableExists(c, table), "нет таблицы: " + table);
            }
        }

        // Инвариант 2: partial index — максимум одна GRANTED на драфт
        try (Connection c = POSTGRES.createConnection("")) {
            exec(c, "INSERT INTO chat_session (id, channel, external_chat_id) VALUES "
                    + "('00000000-0000-4000-8000-000000000001', 'telegram', 'chat-1')");
            exec(c, "INSERT INTO payment_draft (id, session_id, account_id, amount_minor, currency, "
                    + "recipient_unp, recipient_name, purpose, idempotency_key, expires_at) VALUES "
                    + "('00000000-0000-4000-8000-000000000002', '00000000-0000-4000-8000-000000000001', "
                    + "'ACC-1', 120000, 'BYN', '193000003', 'ООО «Поставщик-Синт»', 'Оплата', "
                    + "'00000000-0000-4000-8000-000000000003', now() + interval '1 day')");
            exec(c, "INSERT INTO payment_confirmation (id, draft_id, state) VALUES "
                    + "('00000000-0000-4000-8000-000000000004', '00000000-0000-4000-8000-000000000002', 'GRANTED')");

            // Вторая GRANTED на тот же драфт должна быть запрещена partial unique index
            assertThrows(Exception.class, () ->
                    exec(c, "INSERT INTO payment_confirmation (id, draft_id, state) VALUES "
                            + "('00000000-0000-4000-8000-000000000005', "
                            + "'00000000-0000-4000-8000-000000000002', 'GRANTED')"));

            int granted = queryCount(c, "SELECT count(*) FROM payment_confirmation WHERE state = 'GRANTED'");
            assertEquals(1, granted, "GRANTED должна остаться ровно одна");
        }
    }

    private static boolean tableExists(Connection c, String table) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM information_schema.tables WHERE table_name = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void exec(Connection c, String sql) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.execute();
        }
    }

    private static int queryCount(Connection c, String sql) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
