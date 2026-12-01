package com.enerjy.bankService;

import com.enerjy.bankService.agent.AgentOrchestrator;
import com.enerjy.bankService.agent.Intent;
import com.enerjy.bankService.agent.IntentRequest;
import com.enerjy.bankService.bank.BankPort;
import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.MockBankAdapter;
import com.enerjy.bankService.bank.MockProperties;
import com.enerjy.bankService.trace.TraceSink;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 2: реальный Spring-контекст (профиль mock, Flyway, scheduling, TTL-джоба)
 * поднимается на embedded PostgreSQL — Docker не нужен. Сквозной поиск через
 * бины оркестратора доказывает связность проводки.
 *
 * Wave 5: профиль mock теперь -> HttpClientBankAdapter (сеть к мок-банку). Для
 * теста проводки подставляем in-memory MockBankAdapter как @Primary BankPort
 * (HTTP-клиент тестируется отдельно в HttpClientBankAdapterTest).
 */
@SpringBootTest(properties = {"payment.confirmation.sweep-interval=PT1H"})
class SpringWiringDbTest {

    @TestConfiguration
    static class InMemoryBankConfig {
        @Bean
        @Primary
        BankPort bankPort(TraceSink trace) {
            return new MockBankAdapter(new MockProperties(), trace, new Contracts(
                    Path.of("..", "contracts").toAbsolutePath().normalize().toString()));
        }
    }

    private static EmbeddedPostgres postgres;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        try {
            if (postgres == null) {
                postgres = EmbeddedPostgres.builder().start();
            }
            registry.add("spring.datasource.url",
                    () -> postgres.getJdbcUrl("postgres", "postgres"));
            registry.add("spring.datasource.username", () -> "postgres");
            registry.add("spring.datasource.password", () -> "");
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось поднять embedded PostgreSQL", e);
        }
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
            postgres = null;
        }
    }

    @Autowired
    private AgentOrchestrator orchestrator;

    @Test
    void contextBootsWithMockProfileAndSearchFlowWorks() {
        IntentRequest search = new IntentRequest(Intent.SEARCH_TXNS,
                Map.of("dateFrom", "2026-06-01T00:00:00Z", "dateTo", "2026-12-31T00:00:00Z"),
                1.0, "покажи поступления");
        String reply = orchestrator.handle("web", "spring-" + UUID.randomUUID(), search);
        assertTrue(reply.contains("Нашёл"), reply);
    }
}
