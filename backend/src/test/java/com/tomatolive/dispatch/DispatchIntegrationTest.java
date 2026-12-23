package com.tomatolive.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.config.PaymentProperties;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.scheduler.OfferExpirationScheduler;
import com.tomatolive.dispatch.service.DispatchService;
import com.tomatolive.dispatch.service.OfferAcceptanceService;
import com.tomatolive.dispatch.service.OfferExpirationService;
import com.tomatolive.location.RiderLocationService;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.outbox.OutboxEvent;
import com.tomatolive.outbox.OutboxEventRepository;
import com.tomatolive.outbox.OutboxPublisher;
import com.tomatolive.outbox.OutboxStatus;
import com.tomatolive.payment.PaymentWebhookSignature;
import com.tomatolive.rider.Rider;
import com.tomatolive.rider.RiderRepository;
import com.tomatolive.support.AbstractIntegrationTest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DispatchIntegrationTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class DispatchClockConfig {
        private static final AtomicReference<Instant> NOW =
                new AtomicReference<>(Instant.now());

        static void setNow(Instant instant) {
            NOW.set(instant);
        }

        static void resetToRealNow() {
            NOW.set(Instant.now());
        }

        @Bean
        @Primary
        Clock dispatchTestClock() {
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return NOW.get();
                }
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PaymentProperties paymentProperties;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private DispatchOfferRepository offerRepository;

    @Autowired
    private RiderAssignmentRepository assignmentRepository;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private DispatchService dispatchService;

    @Autowired
    private OfferExpirationService expirationService;

    @Autowired
    private OfferExpirationScheduler expirationScheduler;

    @Autowired
    private OfferAcceptanceService acceptanceService;

    @Autowired
    private OutboxPublisher outboxPublisher;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanGeoAndClock() {
        DispatchClockConfig.setNow(Instant.now());
        redisTemplate.delete(List.of(RiderLocationService.GEO_KEY, RiderLocationService.LAST_SEEN_KEY));
    }

    private JsonNode registerActor(String role, double lat, double lng, int capacity) throws Exception {
        String email = role.toLowerCase() + "-" + UUID.randomUUID() + "@dispatch.test";
        String body = """
                {
                  "email": "%s",
                  "password": "Password123!",
                  "fullName": "Test %s",
                  "role": "%s",
                  "lat": %f,
                  "lng": %f,
                  "capacity": %d
                }
                """.formatted(email, role, role, lat, lng, capacity);
        MvcResult res = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private UUID createPaidAcceptedReadyOrder(String customerToken, String restaurantId, String restaurantToken) throws Exception {
        String orderBody = """
                {
                  "restaurant_id": "%s",
                  "items": [{ "item_name": "Thali", "quantity": 1, "unit_price": 499.00 }],
                  "total": 499.00,
                  "delivery_lat": 19.085,
                  "delivery_lng": 72.885
                }
                """.formatted(restaurantId);
        MvcResult orderRes = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "disp-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andReturn();
        UUID orderId = UUID.fromString(objectMapper.readTree(orderRes.getResponse().getContentAsString()).get("id").asText());

        String webhookJson = """
                {"id":"evt_%s","type":"payment.succeeded","data":{"order_id":"%s","amount":499}}
                """.formatted(UUID.randomUUID(), orderId).trim();
        byte[] raw = webhookJson.getBytes(StandardCharsets.UTF_8);
        String sig = PaymentWebhookSignature.signHeader(
                paymentProperties.webhookSecret(),
                DispatchClockConfig.dispatchTestClock().instant().getEpochSecond(),
                raw
        );
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(raw))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "status": "ACCEPTED" }
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "status": "READY" }
                                """))
                .andExpect(status().isOk());

        return orderId;
    }

    @Test
    void asyncDispatchSelectsNearestRiderAcceptsIdempotentlyAndReleasesCapacity() throws Exception {
        JsonNode customer = registerActor("CUSTOMER", 19.085, 72.885, 1);
        JsonNode restaurant = registerActor("RESTAURANT", 19.0760, 72.8777, 1);
        JsonNode nearRider = registerActor("RIDER", 19.0770, 72.8777, 1);
        JsonNode farRider = registerActor("RIDER", 19.0950, 72.8777, 1);

        UUID nearId = UUID.fromString(nearRider.get("actorId").asText());
        String nearToken = nearRider.get("token").asText();
        UUID farId = UUID.fromString(farRider.get("actorId").asText());
        String farToken = farRider.get("token").asText();

        UUID orderId = createPaidAcceptedReadyOrder(
                customer.get("token").asText(),
                restaurant.get("actorId").asText(),
                restaurant.get("token").asText()
        );

        // Wait for async outbox + RabbitMQ worker to create an offer for nearRider
        AtomicReference<String> offerIdRef = new AtomicReference<>();
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            MvcResult res = mockMvc.perform(get("/api/riders/" + nearId + "/offers")
                            .header("Authorization", "Bearer " + nearToken))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
            assertThat(json.get("offers").size()).isEqualTo(1);
            assertThat(json.get("offers").get(0).get("order_id").asText()).isEqualTo(orderId.toString());
            offerIdRef.set(json.get("offers").get(0).get("offer_id").asText());
        });

        // Far rider has zero offers
        mockMvc.perform(get("/api/riders/" + farId + "/offers")
                        .header("Authorization", "Bearer " + farToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers.length()").value(0));

        // Reserved capacity incremented on nearRider
        Rider nearBeforeAccept = riderRepository.findById(nearId).orElseThrow();
        assertThat(nearBeforeAccept.getReservedCount()).isEqualTo(1);
        assertThat(nearBeforeAccept.getActiveCount()).isZero();

        String offerId = offerIdRef.get();

        // Wrong rider cannot accept nearRider's offer
        mockMvc.perform(post("/api/riders/" + farId + "/offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + farToken))
                .andExpect(status().isForbidden());

        // Near rider accepts with empty body
        mockMvc.perform(post("/api/riders/" + nearId + "/offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + nearToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offer_id").value(offerId))
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.dispatch_status").value("ASSIGNED"));

        // Repeated acceptance by same assigned rider is safe and idempotent
        mockMvc.perform(post("/api/riders/" + nearId + "/offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + nearToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        Rider nearAfterAccept = riderRepository.findById(nearId).orElseThrow();
        assertThat(nearAfterAccept.getReservedCount()).isZero();
        assertThat(nearAfterAccept.getActiveCount()).isEqualTo(1);
        assertThat(assignmentRepository.findByOrderId(orderId)).isPresent();

        // Pickup -> Delivered releases capacity
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + nearToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "status": "PICKED_UP" }
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + nearToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "status": "DELIVERED" }
                                """))
                .andExpect(status().isOk());

        Rider nearAfterDelivery = riderRepository.findById(nearId).orElseThrow();
        assertThat(nearAfterDelivery.getActiveCount()).isZero();
        assertThat(nearAfterDelivery.getReservedCount()).isZero();
    }

    @Test
    void concurrentDispatchWorkersAndDuplicateQueueEventsCreateExactlyOneOffer() throws Exception {
        JsonNode customer = registerActor("CUSTOMER", 19.085, 72.885, 1);
        JsonNode restaurant = registerActor("RESTAURANT", 19.0760, 72.8777, 1);
        UUID orderId = createPaidAcceptedReadyOrder(
                customer.get("token").asText(),
                restaurant.get("actorId").asText(),
                restaurant.get("token").asText()
        );

        // Register rider after READY so initial dispatch found 0 riders; then race 6 dispatch workers + duplicate RabbitMQ message
        JsonNode rider = registerActor("RIDER", 19.0765, 72.8778, 2);
        UUID riderId = UUID.fromString(rider.get("actorId").asText());

        DispatchMessage msg = new DispatchMessage(
                UUID.randomUUID(),
                orderId,
                UUID.fromString(restaurant.get("actorId").asText()),
                19.0760,
                72.8777,
                19.085,
                72.885,
                Instant.now(),
                1
        );

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            tasks.add(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                dispatchService.dispatch(msg);
                return null;
            });
        }
        List<Future<Void>> futures = new ArrayList<>();
        for (Callable<Void> task : tasks) {
            futures.add(pool.submit(task));
        }
        ready.await(5, TimeUnit.SECONDS);
        go.countDown();
        for (Future<Void> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();

        // Also send duplicate RabbitMQ messages directly to the exchange
        rabbitTemplate.convertAndSend(RabbitMqConfig.DISPATCH_EXCHANGE, RabbitMqConfig.ROUTING_KEY_DISPATCH, msg);
        rabbitTemplate.convertAndSend(RabbitMqConfig.DISPATCH_EXCHANGE, RabbitMqConfig.ROUTING_KEY_DISPATCH, msg);

        Thread.sleep(600);

        List<DispatchOffer> offers = offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId);
        assertThat(offers.stream().filter(o -> o.getStatus() == OfferStatus.PENDING).count()).isEqualTo(1);
        Rider updatedRider = riderRepository.findById(riderId).orElseThrow();
        assertThat(updatedRider.getReservedCount()).isEqualTo(1);
    }

    @Test
    void riderCapacityNeverExceededUnderConcurrentOrderBurst() throws Exception {
        JsonNode customer = registerActor("CUSTOMER", 19.085, 72.885, 1);
        JsonNode restaurant = registerActor("RESTAURANT", 19.0760, 72.8777, 1);
        // Single rider with capacity = 2
        JsonNode rider = registerActor("RIDER", 19.0765, 72.8778, 2);
        UUID riderId = UUID.fromString(rider.get("actorId").asText());
        String riderToken = rider.get("token").asText();

        List<UUID> orderIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            orderIds.add(createPaidAcceptedReadyOrder(
                    customer.get("token").asText(),
                    restaurant.get("actorId").asText(),
                    restaurant.get("token").asText()
            ));
        }

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            Rider r = riderRepository.findById(riderId).orElseThrow();
            assertThat(r.getReservedCount()).isEqualTo(2);
            assertThat(r.getActiveCount()).isZero();
        });

        MvcResult offersRes = mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                        .header("Authorization", "Bearer " + riderToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode offers = objectMapper.readTree(offersRes.getResponse().getContentAsString()).get("offers");
        assertThat(offers.size()).isEqualTo(2);

        for (JsonNode o : offers) {
            mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + o.get("offer_id").asText() + "/accept")
                            .header("Authorization", "Bearer " + riderToken))
                    .andExpect(status().isOk());
        }

        Rider afterAccept = riderRepository.findById(riderId).orElseThrow();
        assertThat(afterAccept.getActiveCount()).isEqualTo(2);
        assertThat(afterAccept.getReservedCount()).isZero();

        Integer totalAssigned = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rider_assignments WHERE rider_id = ? AND status = 'ACTIVE'",
                Integer.class, riderId
        );
        assertThat(totalAssigned).isEqualTo(2);
    }

    @Test
    void offerExpirationReassignmentAndAcceptanceVsExpirationRace() throws Exception {
        Instant t0 = Instant.now();
        DispatchClockConfig.setNow(t0);

        JsonNode customer = registerActor("CUSTOMER", 19.085, 72.885, 1);
        JsonNode restaurant = registerActor("RESTAURANT", 19.0760, 72.8777, 1);
        JsonNode nearRider = registerActor("RIDER", 19.0770, 72.8777, 1);
        JsonNode farRider = registerActor("RIDER", 19.0900, 72.8777, 1);

        UUID nearId = UUID.fromString(nearRider.get("actorId").asText());
        String nearToken = nearRider.get("token").asText();
        UUID farId = UUID.fromString(farRider.get("actorId").asText());
        String farToken = farRider.get("token").asText();

        UUID orderId = createPaidAcceptedReadyOrder(
                customer.get("token").asText(),
                restaurant.get("actorId").asText(),
                restaurant.get("token").asText()
        );

        AtomicReference<String> firstOfferId = new AtomicReference<>();
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            MvcResult res = mockMvc.perform(get("/api/riders/" + nearId + "/offers")
                            .header("Authorization", "Bearer " + nearToken))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
            assertThat(json.get("offers").size()).isEqualTo(1);
            firstOfferId.set(json.get("offers").get(0).get("offer_id").asText());
        });

        // Advance clock past 30s TTL
        DispatchClockConfig.setNow(t0.plusSeconds(31));

        // Expired offer cannot be accepted -> 409 OFFER_EXPIRED
        mockMvc.perform(post("/api/riders/" + nearId + "/offers/" + firstOfferId.get() + "/accept")
                        .header("Authorization", "Bearer " + nearToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OFFER_EXPIRED"));

        // Run expiration scheduler -> releases nearRider capacity and dispatches next offer to farRider
        int expiredCount = expirationScheduler.expirePendingOffers();
        assertThat(expiredCount).isGreaterThanOrEqualTo(1);

        Rider nearAfterExpiry = riderRepository.findById(nearId).orElseThrow();
        assertThat(nearAfterExpiry.getReservedCount()).isZero();
        assertThat(nearAfterExpiry.getActiveCount()).isZero();

        AtomicReference<String> secondOfferId = new AtomicReference<>();
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            MvcResult res = mockMvc.perform(get("/api/riders/" + farId + "/offers")
                            .header("Authorization", "Bearer " + farToken))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
            assertThat(json.get("offers").size()).isEqualTo(1);
            assertThat(json.get("offers").get(0).get("order_id").asText()).isEqualTo(orderId.toString());
            secondOfferId.set(json.get("offers").get(0).get("offer_id").asText());
        });

        // Race acceptance vs expiration on the second offer right at expiry boundary
        DispatchOffer secondOffer = offerRepository.findById(UUID.fromString(secondOfferId.get())).orElseThrow();
        DispatchClockConfig.setNow(secondOffer.getExpiresAt());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Future<?> acceptFuture = pool.submit(() -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            try {
                mockMvc.perform(post("/api/riders/" + farId + "/offers/" + secondOffer.getId() + "/accept")
                                .header("Authorization", "Bearer " + farToken))
                        .andReturn();
            } catch (Exception ignored) {
            }
            return null;
        });

        Future<Boolean> expireFuture = pool.submit(() -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return expirationService.expireSingleOffer(secondOffer.getId());
        });

        ready.await(5, TimeUnit.SECONDS);
        go.countDown();
        acceptFuture.get(10, TimeUnit.SECONDS);
        expireFuture.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        // Invariant: offer is EXPIRED with 0 assignments OR ACCEPTED with 1 assignment, never corrupted
        DispatchOffer finalOffer = offerRepository.findById(secondOffer.getId()).orElseThrow();
        Rider finalFarRider = riderRepository.findById(farId).orElseThrow();
        assertThat(finalOffer.getStatus()).isIn(OfferStatus.EXPIRED, OfferStatus.ACCEPTED);
        if (finalOffer.getStatus() == OfferStatus.EXPIRED) {
            assertThat(finalFarRider.getActiveCount()).isZero();
            assertThat(finalFarRider.getReservedCount()).isZero();
            assertThat(assignmentRepository.existsByOrderId(orderId)).isFalse();
        } else {
            assertThat(finalFarRider.getActiveCount()).isEqualTo(1);
            assertThat(finalFarRider.getReservedCount()).isZero();
            assertThat(assignmentRepository.existsByOrderId(orderId)).isTrue();
        }
    }

    @Test
    void outboxCrashRecoveryAndDelayedNoRiderRetryRecoverCleanly() throws Exception {
        Instant now = Instant.now();
        DispatchClockConfig.setNow(now);

        JsonNode customer = registerActor("CUSTOMER", 19.085, 72.885, 1);
        JsonNode restaurant = registerActor("RESTAURANT", 19.0760, 72.8777, 1);
        UUID customerId = UUID.fromString(customer.get("actorId").asText());
        UUID restaurantId = UUID.fromString(restaurant.get("actorId").asText());

        // 1) Simulate order committed to READY + PENDING outbox row before crash (never published to RabbitMQ yet)
        UUID crashedOrderId = UUID.randomUUID();
        Order order = new Order(
                crashedOrderId,
                customerId,
                restaurantId,
                java.math.BigDecimal.valueOf(399.00),
                "INR",
                19.085,
                72.885,
                "Recovered Rd",
                now
        );
        order.markPaid(now);
        order.markAccepted(now);
        order.markReady(now);
        orderRepository.save(order);

        UUID eventId = UUID.randomUUID();
        String payload = """
                {"event_id":"%s","order_id":"%s","restaurant_id":"%s","restaurant_lat":19.076,"restaurant_lng":72.8777,"delivery_lat":19.085,"delivery_lng":72.885,"ready_at":"%s"}
                """.formatted(eventId, crashedOrderId, restaurantId, now).trim();
        outboxEventRepository.save(new OutboxEvent(eventId, "ORDER", crashedOrderId, "ORDER_READY_FOR_DISPATCH", payload, now));

        // Simulate restart: OutboxPublisher polls & publishes crashed event when NO riders exist yet (triggers RabbitMQ retry queue)
        int published = outboxPublisher.publishPendingBatch();
        assertThat(published).isGreaterThanOrEqualTo(1);
        assertThat(outboxEventRepository.findById(eventId).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);

        // Now bring a rider online shortly after -> RabbitMQ delayed retry delivers the offer automatically
        JsonNode rider = registerActor("RIDER", 19.0765, 72.8778, 1);
        UUID riderId = UUID.fromString(rider.get("actorId").asText());
        String riderToken = rider.get("token").asText();

        Awaitility.await().atMost(Duration.ofSeconds(12)).untilAsserted(() -> {
            MvcResult res = mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                            .header("Authorization", "Bearer " + riderToken))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
            assertThat(json.get("offers").size()).isEqualTo(1);
            assertThat(json.get("offers").get(0).get("order_id").asText()).isEqualTo(crashedOrderId.toString());
        });
    }
}
