package com.enerjy.bankService.mockbank.api;

import com.enerjy.bankService.bank.api.BankApiDataset;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Идемпотентное сидирование нового API при старте (ADR-12/ADR-15):
 * дословные fixtures архива + детерминированный ×10-набор.
 */
@Slf4j
@Component
@Order(20)
@RequiredArgsConstructor
public class BankApiSeedRunner implements ApplicationRunner {

    private final BankApiRepository repository;
    private final BankApiDataset dataset;

    @Override
    public void run(ApplicationArguments args) {
        int inserted = repository.seedIfEmpty(dataset);
        if (inserted > 0) {
            log.info("Мок-банк API: сидирование завершено ({} клиентов, источник {})",
                    inserted, dataset.root());
        }
    }
}
