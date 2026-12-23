package com.tomatolive.dispatch.service;

import com.tomatolive.config.DispatchProperties;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.DispatchMessage;
import com.tomatolive.dispatch.DispatchOffer;
import com.tomatolive.dispatch.OfferStatus;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.location.NearbyRider;
import com.tomatolive.location.RiderLocationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

    private final DispatchOfferRepository offerRepository;
    private final OfferExpirationService expirationService;
    private final RiderLocationService locationService;
    private final DispatchReservationService reservationService;
    private final DispatchProperties dispatchProperties;
    private final RabbitTemplate rabbitTemplate;
    private final Clock clock;

    public DispatchService(
            DispatchOfferRepository offerRepository,
            OfferExpirationService expirationService,
            RiderLocationService locationService,
            DispatchReservationService reservationService,
            DispatchProperties dispatchProperties,
            RabbitTemplate rabbitTemplate,
            Clock clock
    ) {
        this.offerRepository = offerRepository;
        this.expirationService = expirationService;
        this.locationService = locationService;
        this.reservationService = reservationService;
        this.dispatchProperties = dispatchProperties;
        this.rabbitTemplate = rabbitTemplate;
        this.clock = clock;
    }

    public DispatchReservationService.ReservationResult dispatch(DispatchMessage message) {
        // Inline-expire any past-due pending offer on this order before selecting the next rider.
        Optional<DispatchOffer> pendingOpt = offerRepository.findPendingOfferByOrderId(message.orderId());
        if (pendingOpt.isPresent()) {
            DispatchOffer pending = pendingOpt.get();
            if (pending.getStatus() == OfferStatus.PENDING && !pending.getExpiresAt().isAfter(clock.instant())) {
                expirationService.expireSingleOffer(pending.getId());
            } else {
                return new DispatchReservationService.ReservationResult(
                        DispatchReservationService.Outcome.ALREADY_HANDLED,
                        pending.getId(),
                        pending.getRiderId()
                );
            }
        }

        // Perform Redis GEO queries outside PostgreSQL row locks.
        List<NearbyRider> candidates = findCandidateRiders(message);
        DispatchReservationService.ReservationResult result =
                reservationService.tryReserveAndCreateOffer(message, candidates);

        if (result.outcome() == DispatchReservationService.Outcome.NO_RIDER_RETRY) {
            scheduleDelayedRetry(message);
        }
        return result;
    }

    private List<NearbyRider> findCandidateRiders(DispatchMessage message) {
        Set<UUID> previouslyTried = new HashSet<>(offerRepository.findPreviouslyOfferedRiderIds(message.orderId()));

        List<NearbyRider> primary = locationService.findNearbyOnlineRiders(
                message.restaurantLat(),
                message.restaurantLng(),
                dispatchProperties.searchRadiusKm(),
                dispatchProperties.candidateLimit()
        );
        List<NearbyRider> filtered = filterUntried(primary, previouslyTried);
        if (!filtered.isEmpty()) {
            return filtered;
        }

        List<NearbyRider> expanded = locationService.findNearbyOnlineRiders(
                message.restaurantLat(),
                message.restaurantLng(),
                dispatchProperties.expandedSearchRadiusKm(),
                dispatchProperties.candidateLimit()
        );
        List<NearbyRider> expandedUntried = filterUntried(expanded, previouslyTried);
        if (!expandedUntried.isEmpty()) {
            return expandedUntried;
        }

        // On later attempts, allow retrying previously timed-out riders in case no other rider exists nearby.
        if (message.attemptNumber() >= 3) {
            return expanded.isEmpty() ? primary : expanded;
        }
        return List.of();
    }

    private List<NearbyRider> filterUntried(List<NearbyRider> riders, Set<UUID> previouslyTried) {
        if (previouslyTried.isEmpty()) {
            return riders;
        }
        List<NearbyRider> result = new ArrayList<>(riders.size());
        for (NearbyRider rider : riders) {
            if (!previouslyTried.contains(rider.riderId())) {
                result.add(rider);
            }
        }
        return result;
    }

    private void scheduleDelayedRetry(DispatchMessage message) {
        DispatchMessage nextMessage = message.withAttempt(message.attemptNumber() + 1);
        String ttl = Long.toString(dispatchProperties.retryDelayMs());
        MessagePostProcessor postProcessor = msg -> {
            msg.getMessageProperties().setExpiration(ttl);
            return msg;
        };
        try {
            rabbitTemplate.convertAndSend(
                    RabbitMqConfig.DISPATCH_EXCHANGE,
                    RabbitMqConfig.ROUTING_KEY_RETRY,
                    nextMessage,
                    postProcessor
            );
            log.debug("Scheduled dispatch retry attempt={} for order={}", nextMessage.attemptNumber(), message.orderId());
        } catch (Exception ex) {
            log.warn("Failed to enqueue delayed retry for order={}", message.orderId(), ex);
        }
    }
}
