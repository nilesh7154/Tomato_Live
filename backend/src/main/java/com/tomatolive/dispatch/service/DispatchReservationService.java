package com.tomatolive.dispatch.service;

import com.tomatolive.config.DispatchProperties;
import com.tomatolive.dispatch.DispatchMessage;
import com.tomatolive.dispatch.DispatchOffer;
import com.tomatolive.dispatch.DispatchStatus;
import com.tomatolive.dispatch.OfferStatus;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.location.NearbyRider;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.rider.RiderRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class DispatchReservationService {

    private static final Logger log = LoggerFactory.getLogger(DispatchReservationService.class);

    public enum Outcome {
        OFFER_CREATED,
        ALREADY_HANDLED,
        NO_RIDER_RETRY,
        EXHAUSTED
    }

    public record ReservationResult(Outcome outcome, UUID offerId, UUID riderId) {
    }

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final DispatchOfferRepository offerRepository;
    private final DispatchProperties dispatchProperties;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public DispatchReservationService(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            DispatchOfferRepository offerRepository,
            DispatchProperties dispatchProperties,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.offerRepository = offerRepository;
        this.dispatchProperties = dispatchProperties;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Transactional
    public ReservationResult tryReserveAndCreateOffer(DispatchMessage message, List<NearbyRider> candidates) {
        Order order = orderRepository.findByIdForUpdate(message.orderId()).orElse(null);
        if (order == null
                || order.getStatus() != OrderStatus.READY
                || order.getAssignedRiderId() != null
                || order.getDispatchStatus() == DispatchStatus.ASSIGNED) {
            return new ReservationResult(Outcome.ALREADY_HANDLED, null, null);
        }

        Instant now = clock.instant();
        Optional<DispatchOffer> existingPending = offerRepository.findPendingOfferByOrderId(order.getId());
        if (existingPending.isPresent()) {
            DispatchOffer pending = existingPending.get();
            if (pending.getExpiresAt().isAfter(now)) {
                return new ReservationResult(Outcome.ALREADY_HANDLED, pending.getId(), pending.getRiderId());
            }
            // Expired pending offer found during dispatch; let expiration flow release it before re-dispatch.
            return new ReservationResult(Outcome.NO_RIDER_RETRY, null, null);
        }

        for (NearbyRider candidate : candidates) {
            int reserved = riderRepository.tryReserveCapacity(candidate.riderId(), now);
            if (reserved == 1) {
                UUID offerId = UUID.randomUUID();
                Instant expiresAt = now.plusSeconds(dispatchProperties.offerTtlSeconds());
                DispatchOffer offer = new DispatchOffer(
                        offerId,
                        order.getId(),
                        candidate.riderId(),
                        message.attemptNumber(),
                        candidate.distanceKm() * 1000.0,
                        expiresAt,
                        now
                );
                offerRepository.save(offer);
                order.markOfferSent(now);
                orderRepository.save(order);

                meterRegistry.counter("tomatolive.dispatch.offers.created").increment();
                if (order.getReadyAt() != null && !now.isBefore(order.getReadyAt())) {
                    meterRegistry.timer("tomatolive.dispatch.latency")
                            .record(Duration.between(order.getReadyAt(), now));
                }
                log.info("Created offer={} for order={} rider={} attempt={} distanceKm={}",
                        offerId, order.getId(), candidate.riderId(), message.attemptNumber(), candidate.distanceKm());
                return new ReservationResult(Outcome.OFFER_CREATED, offerId, candidate.riderId());
            }
        }

        if (message.attemptNumber() < dispatchProperties.maxDispatchAttempts()) {
            order.markSearching(now);
            orderRepository.save(order);
            return new ReservationResult(Outcome.NO_RIDER_RETRY, null, null);
        }

        order.markExhausted(now);
        orderRepository.save(order);
        meterRegistry.counter("tomatolive.dispatch.failures", "reason", "exhausted").increment();
        log.warn("Dispatch exhausted for order={} after {} attempts", order.getId(), message.attemptNumber());
        return new ReservationResult(Outcome.EXHAUSTED, null, null);
    }
}
