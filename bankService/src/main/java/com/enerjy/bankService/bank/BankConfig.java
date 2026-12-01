package com.enerjy.bankService.bank;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Проводка мок-слоя: Contracts — путь к каталогу контрактов
 * (mock.contracts-path или авто-поиск). MockProperties регистрируется
 * @ConfigurationPropertiesScan на главном классе.
 */
@Configuration
public class BankConfig {

    @Bean
    public Contracts contracts(MockProperties properties) {
        return new Contracts(properties.getContractsPath());
    }
}
