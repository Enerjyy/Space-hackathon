package com.enerjy.bankService.testsupport;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;

/**
 * Embedded PostgreSQL 16 для Wave 2 без Docker: процесс поднимается внутри JVM,
 * схема ведётся настоящим Flyway (V1 + V2).
 */
public abstract class EmbeddedPostgresBase {

    private static EmbeddedPostgres postgres;

    @BeforeAll
    static void startPostgres() throws IOException {
        if (postgres != null) {
            return;
        }
        postgres = EmbeddedPostgres.builder().start();
        String url = postgres.getJdbcUrl("postgres", "postgres");
        Flyway.configure()
                .dataSource(url, "postgres", "")
                .load()
                .migrate();
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
            postgres = null;
        }
    }

    protected static JdbcTemplate jdbc() {
        return new JdbcTemplate(postgres.getPostgresDatabase());
    }
}
