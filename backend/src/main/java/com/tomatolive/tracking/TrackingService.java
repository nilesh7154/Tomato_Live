package com.tomatolive.tracking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.config.TrackingProperties;
import com.tomatolive.dispatch.DispatchAssignedEvent;
import com.tomatolive.location.RiderLocationService;
import com.tomatolive.location.RiderLocationSnapshot;
import com.tomatolive.location.RiderLocationUpdatedEvent;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatusChangedEvent;
import com.tomatolive.restaurant.Restaurant;
import com.tomatolive.restaurant.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.security.SecurityUtils;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class TrackingService implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);

    private record SubscriberEntry(
            UUID orderId,
            AtomicReference<UUID> assignedRiderId,
            SseEmitter emitter,
            AtomicReference<String> lastLocationKey
    ) {
    }

    private final OrderRepository orderRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderLocationService riderLocationService;
    private final EtaCalculator etaCalculator;
    private final TrackingProperties trackingProperties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SubscriberEntry>> subscribersByOrder =
            new ConcurrentHashMap<>();
    private final AtomicLong eventSequence = new AtomicLong(0);

    public TrackingService(
            OrderRepository orderRepository,
            RestaurantRepository restaurantRepository,
            RiderLocationService riderLocationService,
            EtaCalculator etaCalculator,
            TrackingProperties trackingProperties,
            ObjectMapper objectMapper,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.orderRepository = orderRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderLocationService = riderLocationService;
        this.etaCalculator = etaCalculator;
        this.trackingProperties = trackingProperties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    public SseEmitter subscribe(AuthenticatedUser currentUser, UUID orderId, String lastEventId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
        SecurityUtils.requireCustomerAccess(currentUser, order.getCustomerId());

        SseEmitter emitter = new SseEmitter(trackingProperties.emitterTimeoutMs());
        SubscriberEntry entry = new SubscriberEntry(
                orderId,
                new AtomicReference<>(order.getAssignedRiderId()),
                emitter,
                new AtomicReference<>(null)
        );

        TrackingEventPayload initialSnapshot = buildSnapshot(order);
        if (!sendTrackingEvent(entry, initialSnapshot)) {
            return emitter;
        }

        if (order.getStatus().isTerminal()) {
            emitter.complete();
            return emitter;
        }

        subscribersByOrder.compute(orderId, (key, entries) -> {
            if (entries == null) entries = new CopyOnWriteArrayList<>();
            entries.add(entry);
            return entries;
        });
        meterRegistry.counter("tomatolive.tracking.subscriptions.opened").increment();

        Runnable cleanup = () -> removeSubscriber(orderId, entry);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            emitter.complete();
        });
        emitter.onError(ex -> cleanup.run());

        log.debug("SSE tracking subscribed order={} lastEventId={}", orderId, lastEventId);
        return emitter;
    }

    public TrackingEventPayload buildSnapshotForOrder(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
        return buildSnapshot(order);
    }

    @Async("dispatchTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        CopyOnWriteArrayList<SubscriberEntry> entries = subscribersByOrder.get(event.orderId());
        if (entries == null || entries.isEmpty()) {
            return;
        }
        orderRepository.findById(event.orderId()).ifPresent(order -> {
            TrackingEventPayload payload = buildSnapshot(order);
            for (SubscriberEntry entry : entries) {
                entry.assignedRiderId().set(order.getAssignedRiderId());
                if (sendTrackingEvent(entry, payload) && order.getStatus().isTerminal()) {
                    removeSubscriber(event.orderId(), entry);
                    entry.emitter().complete();
                }
            }
        });
    }

    @Async("dispatchTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDispatchAssigned(DispatchAssignedEvent event) {
        CopyOnWriteArrayList<SubscriberEntry> entries = subscribersByOrder.get(event.orderId());
        if (entries == null || entries.isEmpty()) {
            return;
        }
        orderRepository.findById(event.orderId()).ifPresent(order -> {
            TrackingEventPayload payload = buildSnapshot(order);
            for (SubscriberEntry entry : entries) {
                entry.assignedRiderId().set(event.riderId());
                sendTrackingEvent(entry, payload);
            }
        });
    }

    @EventListener
    public void onLocalRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        pushRiderLocationToSubscribers(event);
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String json = new String(message.getBody(), StandardCharsets.UTF_8);
            RiderLocationUpdatedEvent event = objectMapper.readValue(json, RiderLocationUpdatedEvent.class);
            pushRiderLocationToSubscribers(event);
        } catch (Exception ex) {
            log.debug("Failed to parse Redis Pub/Sub location message", ex);
        }
    }

    @Scheduled(fixedDelayString = "${app.tracking.heartbeat-interval-ms:15000}")
    public void sendHeartbeats() {
        if (subscribersByOrder.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        Map<String, Object> heartbeat = Map.of("timestamp", now.toString());
        for (Map.Entry<UUID, CopyOnWriteArrayList<SubscriberEntry>> mapEntry : subscribersByOrder.entrySet()) {
            UUID orderId = mapEntry.getKey();
            // Reconcile missed events, remote status changes and riders who stopped pinging.
            TrackingEventPayload latest;
            try {
                latest = buildSnapshotForOrder(orderId);
            } catch (RuntimeException ex) {
                log.warn("Tracking refresh failed for order {}", orderId, ex);
                continue;
            }
            for (SubscriberEntry entry : mapEntry.getValue()) {
                entry.assignedRiderId().set(latest.riderId());
                if (!sendTrackingEvent(entry, latest)) continue;
                if (latest.status().isTerminal()) {
                    removeSubscriber(orderId, entry);
                    entry.emitter().complete();
                    continue;
                }
                try {
                    entry.emitter().send(SseEmitter.event()
                            .id("hb-" + eventSequence.incrementAndGet())
                            .name("heartbeat")
                            .data(heartbeat));
                } catch (IOException | IllegalStateException ex) {
                    removeSubscriber(orderId, entry);
                }
            }
        }
    }

    public int activeSubscriberCount(UUID orderId) {
        CopyOnWriteArrayList<SubscriberEntry> list = subscribersByOrder.get(orderId);
        return list != null ? list.size() : 0;
    }

    private void pushRiderLocationToSubscribers(RiderLocationUpdatedEvent event) {
        if (subscribersByOrder.isEmpty()) {
            return;
        }
        String dedupeKey = event.riderId() + ":" + event.timestamp().toEpochMilli();
        for (Map.Entry<UUID, CopyOnWriteArrayList<SubscriberEntry>> mapEntry : subscribersByOrder.entrySet()) {
            UUID orderId = mapEntry.getKey();
            List<SubscriberEntry> matching = mapEntry.getValue().stream()
                    .filter(s -> event.riderId().equals(s.assignedRiderId().get()))
                    .toList();
            if (matching.isEmpty()) {
                continue;
            }
            orderRepository.findById(orderId).ifPresent(order -> {
                if (order.getStatus().isTerminal()) {
                    TrackingEventPayload terminalPayload = buildSnapshot(order);
                    for (SubscriberEntry entry : matching) {
                        sendTrackingEvent(entry, terminalPayload);
                        removeSubscriber(orderId, entry);
                        entry.emitter().complete();
                    }
                    return;
                }
                if (!event.riderId().equals(order.getAssignedRiderId())) return;
                TrackingEventPayload payload = buildSnapshot(order);
                for (SubscriberEntry entry : matching) {
                    String prev = entry.lastLocationKey().getAndSet(dedupeKey);
                    if (!dedupeKey.equals(prev)) {
                        sendTrackingEvent(entry, payload);
                    }
                }
            });
        }
    }

    private TrackingEventPayload buildSnapshot(Order order) {
        Restaurant restaurant = restaurantRepository.findById(order.getRestaurantId())
                .orElseThrow(() -> new ResourceNotFoundException("RESTAURANT_NOT_FOUND", "Restaurant not found"));

        UUID riderId = order.getAssignedRiderId();
        RiderLocationSnapshot riderLoc = null;
        if (riderId != null && !order.getStatus().isTerminal()) {
            riderLoc = riderLocationService.getRiderLocation(riderId).orElse(null);
        }

        EtaCalculator.EtaResult eta = etaCalculator.calculate(order, restaurant, riderLoc);

        Double lat = riderLoc != null && riderLoc.online() ? riderLoc.lat() : null;
        Double lng = riderLoc != null && riderLoc.online() ? riderLoc.lng() : null;
        boolean locationStale;
        String locationStatus;
        if (riderId == null) {
            locationStale = false;
            locationStatus = "UNASSIGNED";
        } else if (riderLoc == null) {
            locationStale = true;
            locationStatus = "UNAVAILABLE";
        } else if (!riderLoc.online()) {
            locationStale = true;
            locationStatus = "STALE";
        } else {
            locationStale = false;
            locationStatus = "LIVE";
        }

        return new TrackingEventPayload(
                order.getId(),
                order.getStatus(),
                order.getDispatchStatus(),
                riderId,
                lat,
                lng,
                eta.etaMinutes(),
                eta.isEstimate(),
                locationStale,
                locationStatus,
                clock.instant()
        );
    }

    private boolean sendTrackingEvent(SubscriberEntry entry, TrackingEventPayload payload) {
        try {
            entry.emitter().send(SseEmitter.event()
                    .id(Long.toString(eventSequence.incrementAndGet()))
                    .name("tracking")
                    .data(payload));
            meterRegistry.counter("tomatolive.tracking.events.sent").increment();
            return true;
        } catch (IOException | IllegalStateException ex) {
            removeSubscriber(entry.orderId(), entry);
            return false;
        }
    }

    private void removeSubscriber(UUID orderId, SubscriberEntry entry) {
        subscribersByOrder.computeIfPresent(orderId, (key, list) -> {
            list.remove(entry);
            return list.isEmpty() ? null : list;
        });
    }
}
