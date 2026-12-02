package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.Contracts;
import com.enerjy.bankService.bank.api.BankApiDataset;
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

    /** Данные нового API: fixtures архива + ×10 (bank-api/fixtures, bank-api/generated). */
    @Bean
    public BankApiDataset bankApiDataset(MockBankProperties properties) {
        return new BankApiDataset(properties.getBankApiPath());
    }
}