package com.tomatolive.dispatch.scheduler;

import com.tomatolive.dispatch.service.OfferExpirationService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class OfferExpirationScheduler {

    private final OfferExpirationService expirationService;

    public OfferExpirationScheduler(OfferExpirationService expirationService) {
        this.expirationService = expirationService;
    }

    @Scheduled(fixedDelayString = "${app.dispatch.expiration-poll-interval-ms:2000}")
    public int expirePendingOffers() {
        List<UUID> expiredIds = expirationService.findExpiredOfferIds();
        int count = 0;
        for (UUID offerId : expiredIds) {
            if (expirationService.expireSingleOffer(offerId)) {
                count++;
            }
        }
        return count;
    }
}
