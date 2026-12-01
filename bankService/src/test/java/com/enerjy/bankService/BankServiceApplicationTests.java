package com.enerjy.bankService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Контекст Spring требует живого PostgreSQL (datasource + Flyway).
 * Без БД тест пропускается: SPRING_DATASOURCE_URL задаётся в docker-compose.
 * Полноценные интеграционные тесты с Testcontainers появятся в Wave 2.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SPRING_DATASOURCE_URL", matches = ".+")
class BankServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
