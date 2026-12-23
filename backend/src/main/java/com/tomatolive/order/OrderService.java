package com.tomatolive.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.auth.UserRole;
import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.customer.Customer;
import com.tomatolive.customer.CustomerRepository;
import com.tomatolive.dispatch.DispatchStatus;
import com.tomatolive.dispatch.service.RiderCapacityReleaseService;
import com.tomatolive.outbox.OutboxCommittedEvent;
import com.tomatolive.outbox.OutboxEvent;
import com.tomatolive.outbox.OutboxEventRepository;
import com.tomatolive.payment.Payment;
import com.tomatolive.payment.PaymentRepository;
import com.tomatolive.payment.PaymentStatus;
import com.tomatolive.restaurant.Restaurant;
import com.tomatolive.restaurant.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class OrderService {

    public record CreateOrderResult(OrderResponse order, boolean created) {
    }

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final OrderStatusHistoryRepository statusHistoryRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final PaymentRepository paymentRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final RiderCapacityReleaseService capacityReleaseService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            OrderStatusHistoryRepository statusHistoryRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            PaymentRepository paymentRepository,
            OutboxEventRepository outboxEventRepository,
            RiderCapacityReleaseService capacityReleaseService,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.statusHistoryRepository = statusHistoryRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.paymentRepository = paymentRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.capacityReleaseService = capacityReleaseService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional
    public CreateOrderResult createOrder(
            AuthenticatedUser currentUser,
            String idempotencyKeyHeader,
            CreateOrderRequest request
    ) {
        if (currentUser.role() != UserRole.CUSTOMER || currentUser.actorId() == null) {
            throw new ForbiddenException("FORBIDDEN", "Only authenticated customers can place orders");
        }

        String normalizedKey = normalizeIdempotencyKey(idempotencyKeyHeader);
        UUID customerId = currentUser.actorId();

        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("CUSTOMER_NOT_FOUND", "Customer profile not found"));

        Restaurant restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> new ResourceNotFoundException("RESTAURANT_NOT_FOUND", "Restaurant not found"));
        if (!restaurant.isOpen()) {
            throw new ConflictException("RESTAURANT_CLOSED", "Restaurant is currently closed");
        }

        Double deliveryLat = request.deliveryLat() != null ? request.deliveryLat() : customer.getDefaultLat();
        Double deliveryLng = request.deliveryLng() != null ? request.deliveryLng() : customer.getDefaultLng();
        if (deliveryLat == null || deliveryLng == null) {
            throw new BadRequestException("MISSING_DELIVERY_COORDINATES",
                    "Delivery coordinates (delivery_lat, delivery_lng) are required");
        }

        List<NormalizedItem> normalizedItems = normalizeAndValidateItems(request.items(), request.total());
        BigDecimal computedTotal = normalizedItems.stream()
                .map(NormalizedItem::lineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        String deliveryAddress = request.deliveryAddress() != null ? request.deliveryAddress().trim() : null;
        String requestHash = computeRequestHash(
                request.restaurantId(),
                normalizedItems,
                computedTotal,
                deliveryLat,
                deliveryLng,
                deliveryAddress
        );

        Instant now = clock.instant();
        UUID claimId = null;
        if (normalizedKey != null) {
            claimId = UUID.randomUUID();
            int claimed = idempotencyKeyRepository.tryClaimKey(
                    claimId,
                    customerId,
                    normalizedKey,
                    requestHash,
                    HttpStatus.CREATED.value(),
                    now
            );
            if (claimed == 0) {
                IdempotencyKey existing = idempotencyKeyRepository
                        .findByCustomerIdAndIdempotencyKey(customerId, normalizedKey)
                        .orElseThrow(() -> new ConflictException("IDEMPOTENCY_CONFLICT", "Idempotency key conflict"));

                if (!existing.getRequestHash().equals(requestHash)) {
                    throw new ConflictException("IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key was already used with a different request payload");
                }
                if (existing.getOrderId() == null) {
                    throw new ConflictException("IDEMPOTENCY_IN_PROGRESS",
                            "A concurrent request with this Idempotency-Key is in progress");
                }
                return new CreateOrderResult(loadOrderResponse(existing.getOrderId()), false);
            }
        }

        UUID orderId = UUID.randomUUID();
        Order order = new Order(
                orderId,
                customerId,
                restaurant.getId(),
                computedTotal,
                "INR",
                deliveryLat,
                deliveryLng,
                deliveryAddress,
                now
        );
        orderRepository.save(order);

        List<OrderItem> items = new ArrayList<>(normalizedItems.size());
        for (NormalizedItem item : normalizedItems) {
            items.add(new OrderItem(
                    UUID.randomUUID(),
                    orderId,
                    item.name(),
                    item.quantity(),
                    item.unitPrice(),
                    item.lineTotal()
            ));
        }
        orderItemRepository.saveAll(items);

        OrderStatusHistory placedHistory = new OrderStatusHistory(
                UUID.randomUUID(),
                orderId,
                null,
                OrderStatus.PLACED,
                currentUser.userId(),
                currentUser.role(),
                "Order placed",
                now
        );
        statusHistoryRepository.save(placedHistory);

        Payment pendingPayment = new Payment(UUID.randomUUID(), orderId, computedTotal, "INR", now);
        paymentRepository.save(pendingPayment);

        if (claimId != null) {
            idempotencyKeyRepository.attachOrder(claimId, orderId, HttpStatus.CREATED.value());
        }

        return new CreateOrderResult(toResponse(order, items, List.of(placedHistory)), true);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(AuthenticatedUser currentUser, UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));

        assertCanViewOrder(currentUser, order);
        return toResponse(
                order,
                orderItemRepository.findByOrderId(orderId),
                statusHistoryRepository.findByOrderIdOrderByChangedAtAsc(orderId)
        );
    }

    @Transactional
    public OrderResponse updateStatus(
            AuthenticatedUser currentUser,
            UUID orderId,
            UpdateOrderStatusRequest request
    ) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));

        OrderStatus currentStatus = order.getStatus();
        OrderStatus targetStatus = request.status();

        if (currentStatus.isTerminal()) {
            assertRoleForTerminalError(currentUser, order);
            throw new ConflictException("ILLEGAL_STATE_TRANSITION",
                    "Cannot transition terminal order from " + currentStatus + " to " + targetStatus);
        }

        Instant now = clock.instant();
        String reason = request.reason() != null && !request.reason().isBlank() ? request.reason().trim() : null;

        switch (targetStatus) {
            case PLACED -> {
                assertRestaurantOrAdmin(currentUser, order);
                throw new ConflictException("ILLEGAL_STATE_TRANSITION",
                        "Cannot transition order back to PLACED from " + currentStatus);
            }
            case ACCEPTED -> {
                assertRestaurantOrAdmin(currentUser, order);
                if (currentStatus != OrderStatus.PLACED) {
                    throw new ConflictException("ILLEGAL_STATE_TRANSITION",
                            "Order can only transition to ACCEPTED from PLACED, current: " + currentStatus);
                }
                if (order.getPaymentStatus() != PaymentStatus.PAID) {
                    throw new ConflictException("PAYMENT_REQUIRED",
                            "Order cannot be accepted before payment succeeds");
                }
                order.markAccepted(now);
                recordHistory(order, currentStatus, OrderStatus.ACCEPTED, currentUser,
                        reason != null ? reason : "Order accepted by restaurant", now);
            }
            case READY -> {
                assertRestaurantOrAdmin(currentUser, order);
                if (currentStatus != OrderStatus.ACCEPTED) {
                    throw new ConflictException("ILLEGAL_STATE_TRANSITION",
                            "Order can only transition to READY from ACCEPTED, current: " + currentStatus);
                }
                Restaurant restaurant = restaurantRepository.findById(order.getRestaurantId())
                        .orElseThrow(() -> new ResourceNotFoundException("RESTAURANT_NOT_FOUND", "Restaurant not found"));
                order.markReady(now);
                recordHistory(order, currentStatus, OrderStatus.READY, currentUser,
                        reason != null ? reason : "Order ready for pickup", now);
                persistDispatchOutboxEvent(order, restaurant, now);
            }
            case PICKED_UP -> {
                assertAssignedRiderOrAdmin(currentUser, order);
                if (currentStatus != OrderStatus.READY) {
                    throw new ConflictException("ILLEGAL_STATE_TRANSITION",
                            "Order can only transition to PICKED_UP from READY, current: " + currentStatus);
                }
                if (order.getAssignedRiderId() == null || order.getDispatchStatus() != DispatchStatus.ASSIGNED) {
                    throw new ConflictException("RIDER_NOT_ASSIGNED",
                            "Confirmed rider assignment is required before pickup");
                }
                order.markPickedUp(now);
                recordHistory(order, currentStatus, OrderStatus.PICKED_UP, currentUser,
                        reason != null ? reason : "Order picked up by rider", now);
            }
            case DELIVERED -> {
                assertAssignedRiderOrAdmin(currentUser, order);
                if (currentStatus != OrderStatus.PICKED_UP) {
                    throw new ConflictException("ILLEGAL_STATE_TRANSITION",
                            "Order can only transition to DELIVERED from PICKED_UP, current: " + currentStatus);
                }
                order.markDelivered(now);
                recordHistory(order, currentStatus, OrderStatus.DELIVERED, currentUser,
                        reason != null ? reason : "Order delivered to customer", now);
                capacityReleaseService.releaseOnDelivery(order.getId(), now);
            }
            case CANCELLED -> handleCancellation(currentUser, order, currentStatus, reason, now);
        }

        orderRepository.save(order);
        eventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(),
                order.getStatus(),
                order.getAssignedRiderId(),
                now
        ));
        return toResponse(
                order,
                orderItemRepository.findByOrderId(orderId),
                statusHistoryRepository.findByOrderIdOrderByChangedAtAsc(orderId)
        );
    }

    private void handleCancellation(
            AuthenticatedUser currentUser,
            Order order,
            OrderStatus currentStatus,
            String reason,
            Instant now
    ) {
        switch (currentUser.role()) {
            case CUSTOMER -> {
                if (!order.getCustomerId().equals(currentUser.actorId())) {
                    throw new ForbiddenException("FORBIDDEN", "You can only cancel your own orders");
                }
                if (currentStatus != OrderStatus.PLACED && currentStatus != OrderStatus.ACCEPTED) {
                    throw new ConflictException("CANCELLATION_NOT_ALLOWED",
                            "Customers can only cancel orders in PLACED or ACCEPTED status");
                }
            }
            case RESTAURANT -> {
                if (!order.getRestaurantId().equals(currentUser.actorId())) {
                    throw new ForbiddenException("FORBIDDEN", "You can only cancel orders for your restaurant");
                }
                if (currentStatus != OrderStatus.PLACED
                        && currentStatus != OrderStatus.ACCEPTED
                        && currentStatus != OrderStatus.READY) {
                    throw new ConflictException("CANCELLATION_NOT_ALLOWED",
                            "Restaurants cannot cancel an order after pickup");
                }
            }
            case ADMIN -> {
                // Admin can cancel any non-terminal order (PLACED, ACCEPTED, READY, PICKED_UP).
            }
            case RIDER -> throw new ForbiddenException("FORBIDDEN", "Riders cannot cancel orders");
        }

        if (order.getPaymentStatus() == PaymentStatus.PAID) {
            paymentRepository.findByOrderId(order.getId()).ifPresent(payment -> {
                payment.markRefunded(now);
                paymentRepository.save(payment);
            });
        }
        order.markCancelled(reason != null ? reason : "Order cancelled", now);
        recordHistory(order, currentStatus, OrderStatus.CANCELLED, currentUser,
                reason != null ? reason : "Order cancelled", now);
        capacityReleaseService.releaseOnCancellation(order.getId(), now);
    }

    private void persistDispatchOutboxEvent(Order order, Restaurant restaurant, Instant now) {
        UUID eventId = UUID.randomUUID();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event_id", eventId.toString());
        payload.put("order_id", order.getId().toString());
        payload.put("restaurant_id", restaurant.getId().toString());
        payload.put("restaurant_lat", restaurant.getLat());
        payload.put("restaurant_lng", restaurant.getLng());
        payload.put("delivery_lat", order.getDeliveryLat());
        payload.put("delivery_lng", order.getDeliveryLng());
        payload.put("ready_at", now.toString());

        try {
            String json = objectMapper.writeValueAsString(payload);
            OutboxEvent event = new OutboxEvent(
                    eventId,
                    "ORDER",
                    order.getId(),
                    "ORDER_READY_FOR_DISPATCH",
                    json,
                    now
            );
            outboxEventRepository.save(event);
            eventPublisher.publishEvent(new OutboxCommittedEvent(eventId));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize dispatch outbox payload", e);
        }
    }

    private void recordHistory(
            Order order,
            OrderStatus from,
            OrderStatus to,
            AuthenticatedUser actor,
            String reason,
            Instant now
    ) {
        statusHistoryRepository.save(new OrderStatusHistory(
                UUID.randomUUID(),
                order.getId(),
                from,
                to,
                actor.userId(),
                actor.role(),
                reason,
                now
        ));
    }

    private void assertCanViewOrder(AuthenticatedUser user, Order order) {
        switch (user.role()) {
            case ADMIN -> {
            }
            case CUSTOMER -> {
                if (!order.getCustomerId().equals(user.actorId())) {
                    throw new ForbiddenException("FORBIDDEN", "You can only view your own orders");
                }
            }
            case RESTAURANT -> {
                if (!order.getRestaurantId().equals(user.actorId())) {
                    throw new ForbiddenException("FORBIDDEN", "You can only view your restaurant's orders");
                }
            }
            case RIDER -> {
                if (order.getAssignedRiderId() == null || !order.getAssignedRiderId().equals(user.actorId())) {
                    throw new ForbiddenException("FORBIDDEN", "You can only view orders assigned to you");
                }
            }
        }
    }

    private void assertRestaurantOrAdmin(AuthenticatedUser user, Order order) {
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() != UserRole.RESTAURANT || !order.getRestaurantId().equals(user.actorId())) {
            throw new ForbiddenException("FORBIDDEN", "Only the owning restaurant or ADMIN can perform this update");
        }
    }

    private void assertAssignedRiderOrAdmin(AuthenticatedUser user, Order order) {
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() != UserRole.RIDER) {
            throw new ForbiddenException("FORBIDDEN", "Only the assigned rider or ADMIN can perform this update");
        }
        if (order.getAssignedRiderId() != null && !order.getAssignedRiderId().equals(user.actorId())) {
            throw new ForbiddenException("FORBIDDEN", "You are not assigned to this order");
        }
    }

    private void assertRoleForTerminalError(AuthenticatedUser user, Order order) {
        assertCanViewOrder(user, order);
    }

    private String normalizeIdempotencyKey(String rawHeader) {
        if (rawHeader == null) {
            return null;
        }
        String trimmed = rawHeader.trim();
        if (trimmed.isEmpty() || trimmed.length() > 255) {
            throw new BadRequestException("INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key header must be non-blank and at most 255 characters");
        }
        return trimmed;
    }

    private List<NormalizedItem> normalizeAndValidateItems(
            List<CreateOrderRequest.OrderItemRequest> items,
            BigDecimal suppliedTotal
    ) {
        List<NormalizedItem> normalized = new ArrayList<>(items.size());
        BigDecimal total = BigDecimal.ZERO;
        for (CreateOrderRequest.OrderItemRequest item : items) {
            BigDecimal unitPrice = item.unitPrice().setScale(2, RoundingMode.HALF_UP);
            BigDecimal lineTotal = unitPrice.multiply(BigDecimal.valueOf(item.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            total = total.add(lineTotal);
            normalized.add(new NormalizedItem(item.itemName().trim(), item.quantity(), unitPrice, lineTotal));
        }
        total = total.setScale(2, RoundingMode.HALF_UP);
        if (total.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("INVALID_TOTAL", "Order total must be greater than zero");
        }
        if (suppliedTotal != null && suppliedTotal.setScale(2, RoundingMode.HALF_UP).compareTo(total) != 0) {
            throw new BadRequestException("TOTAL_MISMATCH",
                    "Supplied order total does not match sum of item line totals");
        }
        return normalized;
    }

    private String computeRequestHash(
            UUID restaurantId,
            List<NormalizedItem> items,
            BigDecimal total,
            double deliveryLat,
            double deliveryLng,
            String deliveryAddress
    ) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(restaurantId).append('|')
                .append(total.toPlainString()).append('|')
                .append(String.format(java.util.Locale.ROOT, "%.6f,%.6f", deliveryLat, deliveryLng)).append('|')
                .append(deliveryAddress != null ? deliveryAddress : "");
        for (NormalizedItem item : items) {
            canonical.append('|')
                    .append(item.name()).append(':')
                    .append(item.quantity()).append('@')
                    .append(item.unitPrice().toPlainString());
        }
        return HashUtils.sha256Hex(canonical.toString());
    }

    private OrderResponse loadOrderResponse(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
        return toResponse(
                order,
                orderItemRepository.findByOrderId(orderId),
                statusHistoryRepository.findByOrderIdOrderByChangedAtAsc(orderId)
        );
    }

    public OrderResponse toResponse(
            Order order,
            List<OrderItem> items,
            List<OrderStatusHistory> history
    ) {
        List<OrderResponse.OrderItemView> itemViews = items.stream()
                .map(i -> new OrderResponse.OrderItemView(
                        i.getId(),
                        i.getItemName(),
                        i.getQuantity(),
                        i.getUnitPrice(),
                        i.getLineTotal()))
                .toList();

        List<OrderResponse.StatusHistoryView> historyViews = history.stream()
                .map(h -> new OrderResponse.StatusHistoryView(
                        h.getFromStatus(),
                        h.getToStatus(),
                        h.getChangedByRole(),
                        h.getReason(),
                        h.getChangedAt()))
                .toList();

        return new OrderResponse(
                order.getId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getCustomerId(),
                order.getRestaurantId(),
                order.getAssignedRiderId(),
                order.getPaymentStatus(),
                order.getDispatchStatus(),
                order.getCurrency(),
                order.getDeliveryLat(),
                order.getDeliveryLng(),
                order.getDeliveryAddress(),
                itemViews,
                order.getPlacedAt(),
                order.getPaidAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getAssignedAt(),
                order.getPickedUpAt(),
                order.getDeliveredAt(),
                order.getCancelledAt(),
                order.getCancellationReason(),
                historyViews
        );
    }

    private record NormalizedItem(String name, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {
    }
}
