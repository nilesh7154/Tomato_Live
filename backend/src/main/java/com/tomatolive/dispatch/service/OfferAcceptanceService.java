package com.tomatolive.dispatch.service;

import com.tomatolive.auth.UserRole;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.dispatch.DispatchAssignedEvent;
import com.tomatolive.dispatch.DispatchOffer;
import com.tomatolive.dispatch.DispatchStatus;
import com.tomatolive.dispatch.OfferAcceptedResponse;
import com.tomatolive.dispatch.OfferStatus;
import com.tomatolive.dispatch.RiderAssignment;
import com.tomatolive.dispatch.RiderOffersResponse;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.rider.Rider;
import com.tomatolive.rider.RiderRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.SecurityUtils;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OfferAcceptanceService {

    private final DispatchOfferRepository offerRepository;
    private final RiderAssignmentRepository assignmentRepository;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public OfferAcceptanceService(
            DispatchOfferRepository offerRepository,
            RiderAssignmentRepository assignmentRepository,
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            ApplicationEventPublisher eventPublisher,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.offerRepository = offerRepository;
        this.assignmentRepository = assignmentRepository;
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Transactional(readOnly = true)
    public RiderOffersResponse getPendingOffers(AuthenticatedUser currentUser, UUID riderId) {
        SecurityUtils.requireRiderAccess(currentUser, riderId);
        List<DispatchOffer> activeOffers = offerRepository.findActivePendingOffersForRider(riderId, clock.instant());
        List<RiderOffersResponse.OfferView> views = activeOffers.stream()
                .map(o -> new RiderOffersResponse.OfferView(o.getId().toString(), o.getOrderId().toString()))
                .toList();
        return new RiderOffersResponse(views);
    }

    @Transactional
    public OfferAcceptedResponse acceptOffer(AuthenticatedUser currentUser, UUID riderId, UUID offerId) {
        SecurityUtils.requireRiderAccess(currentUser, riderId);

        DispatchOffer peek = offerRepository.findById(offerId)
                .orElseThrow(() -> new ResourceNotFoundException("OFFER_NOT_FOUND", "Dispatch offer not found"));

        if (currentUser.role() != UserRole.ADMIN && !peek.getRiderId().equals(riderId)) {
            throw new ForbiddenException("FORBIDDEN", "You can only accept offers assigned to you");
        }
        if (!peek.getRiderId().equals(riderId)) {
            throw new ForbiddenException("FORBIDDEN", "Offer does not belong to rider " + riderId);
        }

        // Canonical lock order across all dispatch transactions: orders -> riders -> dispatch_offers
        Order order = orderRepository.findByIdForUpdate(peek.getOrderId())
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
        Rider rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found"));
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ResourceNotFoundException("OFFER_NOT_FOUND", "Dispatch offer not found"));

        // Safe idempotent retry when the same successfully assigned rider repeats acceptance.
        if (offer.getStatus() == OfferStatus.ACCEPTED && riderId.equals(order.getAssignedRiderId())) {
            UUID existingAssignmentId = assignmentRepository.findByOrderId(order.getId())
                    .map(RiderAssignment::getId)
                    .orElse(null);
            return new OfferAcceptedResponse(
                    offer.getId(),
                    order.getId(),
                    riderId,
                    existingAssignmentId,
                    offer.getStatus(),
                    order.getDispatchStatus(),
                    order.getAssignedAt()
            );
        }

        if (order.getStatus() != OrderStatus.READY) {
            meterRegistry.counter("tomatolive.dispatch.assignments.conflicts", "reason", "order_not_ready").increment();
            throw new ConflictException("ORDER_NOT_READY",
                    "Order is in " + order.getStatus() + " state and cannot be assigned");
        }

        if (order.getAssignedRiderId() != null || order.getDispatchStatus() == DispatchStatus.ASSIGNED) {
            meterRegistry.counter("tomatolive.dispatch.assignments.conflicts", "reason", "already_assigned").increment();
            throw new ConflictException("ORDER_ALREADY_ASSIGNED",
                    "Order has already been assigned to another rider");
        }

        Instant now = clock.instant();
        if (offer.getStatus() == OfferStatus.EXPIRED || !offer.getExpiresAt().isAfter(now)) {
            meterRegistry.counter("tomatolive.dispatch.assignments.conflicts", "reason", "offer_expired").increment();
            throw new ConflictException("OFFER_EXPIRED", "Dispatch offer has expired");
        }

        if (offer.getStatus() != OfferStatus.PENDING) {
            meterRegistry.counter("tomatolive.dispatch.assignments.conflicts", "reason", "offer_not_pending").increment();
            throw new ConflictException("OFFER_NOT_PENDING",
                    "Dispatch offer cannot be accepted in status " + offer.getStatus());
        }

        int converted = riderRepository.confirmReservedToActive(rider.getId(), now);
        if (converted != 1) {
            meterRegistry.counter("tomatolive.dispatch.assignments.conflicts", "reason", "capacity_exceeded").increment();
            throw new ConflictException("RIDER_CAPACITY_EXCEEDED",
                    "Rider has reached maximum carrying capacity");
        }

        offer.markAccepted(now);
        offerRepository.save(offer);

        UUID assignmentId = UUID.randomUUID();
        RiderAssignment assignment = new RiderAssignment(assignmentId, order.getId(), riderId, offerId, now);
        assignmentRepository.save(assignment);

        order.markAssigned(riderId, now);
        orderRepository.save(order);

        meterRegistry.counter("tomatolive.dispatch.assignments.confirmed").increment();
        eventPublisher.publishEvent(new DispatchAssignedEvent(order.getId(), riderId, now));

        return new OfferAcceptedResponse(
                offer.getId(),
                order.getId(),
                riderId,
                assignmentId,
                offer.getStatus(),
                order.getDispatchStatus(),
                now
        );
    }
}
