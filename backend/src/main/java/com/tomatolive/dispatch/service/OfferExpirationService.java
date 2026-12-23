package com.tomatolive.dispatch.service;

import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.DispatchMessage;
import com.tomatolive.dispatch.DispatchOffer;
import com.tomatolive.dispatch.OfferStatus;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.restaurant.Restaurant;
import com.tomatolive.restaurant.RestaurantRepository;
import com.tomatolive.rider.Rider;
import com.tomatolive.rider.RiderRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OfferExpirationService {

    private static final Logger log = LoggerFactory.getLogger(OfferExpirationService.class);

    private final DispatchOfferRepository offerRepository;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final RestaurantRepository restaurantRepository;
    private final RabbitTemplate rabbitTemplate;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public OfferExpirationService(
            DispatchOfferRepository offerRepository,
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            RestaurantRepository restaurantRepository,
            RabbitTemplate rabbitTemplate,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.offerRepository = offerRepository;
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.restaurantRepository = restaurantRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Transactional(readOnly = true)
    public List<UUID> findExpiredOfferIds() {
        return offerRepository.findExpiredPendingOfferIds(clock.instant());
    }

    @Transactional
    public boolean expireSingleOffer(UUID offerId) {
        // Query a lightweight projection first so Hibernate L1 cache does not hold a stale DispatchOffer before locking.
        DispatchOfferRepository.OfferHeader header = offerRepository.findHeaderById(offerId).orElse(null);
        if (header == null) {
            return false;
        }

        // Canonical lock order: orders -> riders -> dispatch_offers
        Order order = orderRepository.findByIdForUpdate(header.orderId()).orElse(null);
        Rider rider = riderRepository.findByIdForUpdate(header.riderId()).orElse(null);
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId).orElse(null);

        Instant now = clock.instant();
        if (offer == null
                || offer.getStatus() != OfferStatus.PENDING
                || offer.isCapacityReleased()
                || offer.getExpiresAt().isAfter(now)) {
            return false;
        }

        offer.markExpired(now);
        offerRepository.save(offer);

        if (rider != null) {
            riderRepository.releaseReservedCapacity(rider.getId(), now);
        }

        meterRegistry.counter("tomatolive.dispatch.offers.expired").increment();
        log.info("Expired dispatch offer={} for order={} rider={}", offerId, offer.getOrderId(), offer.getRiderId());

        if (order != null && order.getStatus() == OrderStatus.READY && order.getAssignedRiderId() == null) {
            order.markSearching(now);
            orderRepository.save(order);
            Restaurant restaurant = restaurantRepository.findById(order.getRestaurantId()).orElse(null);
            if (restaurant != null) {
                DispatchMessage nextAttemptMsg = new DispatchMessage(
                        UUID.randomUUID(),
                        order.getId(),
                        restaurant.getId(),
                        restaurant.getLat(),
                        restaurant.getLng(),
                        order.getDeliveryLat(),
                        order.getDeliveryLng(),
                        order.getReadyAt() != null ? order.getReadyAt() : now,
                        offer.getAttemptNumber() + 1
                );
                publishAfterCommit(nextAttemptMsg);
            }
        }
        return true;
    }

    private void publishAfterCommit(DispatchMessage message) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sendToDispatchQueue(message);
                }
            });
        } else {
            sendToDispatchQueue(message);
        }
    }

    private void sendToDispatchQueue(DispatchMessage message) {
        try {
            rabbitTemplate.convertAndSend(
                    RabbitMqConfig.DISPATCH_EXCHANGE,
                    RabbitMqConfig.ROUTING_KEY_DISPATCH,
                    message
            );
        } catch (Exception ex) {
            log.warn("Failed to enqueue reassignment for order={}", message.orderId(), ex);
        }
    }
}
