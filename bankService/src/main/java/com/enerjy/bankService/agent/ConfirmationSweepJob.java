package com.enerjy.bankService.agent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * ADR-6: TTL-джоба молчания. REQUESTED-подтверждения старше TTL
 * переводятся в SILENT_TIMEOUT, драфт закрывается (CANCELLED) —
 * платёж в любом случае не уходит (инвариант 1).
 * TTL настраивается (5 мин по умолчанию, 60 с в demo-профиле).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConfirmationSweepJob {

    private final PaymentRepository payments;
    private final DocumentRepository documents;
    private final SearchOfferRepository searchOffers;
    private final ConfirmationProperties properties;

    /**
     * Интервал свипирования конфигурируется отдельно от TTL
     * (payment.confirmation.sweep-interval, по умолчанию 10 с).
     * @return число закранных подтверждений (платежи + документы) и истёкших
     *         выборов поиска (ADR-17: pending_step search.pick старше TTL
     *         сбрасывает сессию — честное сообщение придёт при следующем ответе)
     */
    @Scheduled(fixedDelayString = "${payment.confirmation.sweep-interval:PT10S}")
    public int sweepExpiredConfirmations() {
        Instant cutoff = Instant.now().minus(properties.getTtl());
        int swept = payments.sweepSilentTimeouts(cutoff);
        swept += documents.sweepSilentTimeouts(cutoff);
        swept += searchOffers.sweepExpiredPicks(cutoff);
        if (swept > 0) {
            log.info("TTL-джоба: закрыто повисших подтверждений/выборов: {}", swept);
        }
        return swept;
    }
}
