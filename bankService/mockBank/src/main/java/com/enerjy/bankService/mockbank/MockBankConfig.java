package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.Contracts;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Проводка общего кода :shared (MOCK_BANK_PLAN §3.1): Contracts — путь к каталогу
 * контрактов (mockbank.contracts-path или авто-поиск). MockBankProperties
 * регистрируется @ConfigurationPropertiesScan на главном классе.
 */
@Configuration
public class MockBankConfig {

    @Bean
    public Contracts contracts(MockBankProperties properties) {
        return new Contracts(properties.getContractsPath());
    }
}