package com.enerjy.bankService.mockbank;

import com.enerjy.bankService.bank.SyntheticDataGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Идемпотентное сидирование 500 синтетических транзакций при старте (MOCK_BANK_PLAN §5).
 * Fixed seed 0x5EED42 — те же данные, что в bankService/тестах.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SeedRunner implements ApplicationRunner {

    private final TransactionRepository transactions;

    @Override
    public void run(ApplicationArguments args) {
        int inserted = transactions.seedIfEmpty(new SyntheticDataGenerator().allTransactions());
        if (inserted > 0) {
            log.info("Мок-банк: засидировано {} синтетических транзакций", inserted);
        } else {
            log.info("Мок-банк: транзакции уже есть ({}), сидирование пропущено", transactions.count());
        }
    }
}