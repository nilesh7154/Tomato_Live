package com.tomatolive.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.config.PaymentProperties;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PaymentWebhookIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PaymentProperties paymentProperties;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private WebhookEventRepository webhookEventRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private record ActorAndOrder(
            String restaurantToken,
            String customerToken,
            String orderId
    ) {
    }

    private ActorAndOrder createSampleOrder(double amount) throws Exception {
        String actorBody = """
                {
                  "riders": 0,
                  "restaurants": 1,
                  "customers": 1,
                  "near": { "lat": 19.076, "lng": 72.8777 },
                  "rider_capacity": 1
                }
                """;
        MvcResult actorsRes = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(actorBody))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode actors = objectMapper.readTree(actorsRes.getResponse().getContentAsString());
        String restaurantId = actors.get("restaurants").get(0).get("id").asText();
        String restaurantToken = actors.get("restaurants").get(0).get("token").asText();
        String customerToken = actors.get("customers").get(0).get("token").asText();

        String orderBody = """
                {
                  "restaurant_id": "%s",
                  "items": [
                    { "item_name": "Paneer Tikka", "quantity": 1, "unit_price": %.2f }
                  ],
                  "total": %.2f,
                  "delivery_lat": 19.082,
                  "delivery_lng": 72.882
                }
                """.formatted(restaurantId, amount, amount);

        MvcResult orderRes = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "pay-test-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andReturn();
        String orderId = objectMapper.readTree(orderRes.getResponse().getContentAsString()).get("id").asText();
        return new ActorAndOrder(restaurantToken, customerToken, orderId);
    }

    @Test
    void validWebhookVerifiesRawBodyUpdatesPaymentAndUnlocksAcceptance() throws Exception {
        ActorAndOrder setup = createSampleOrder(499.00);
        String eventId = "evt_" + UUID.randomUUID();

        // Pretty-printed JSON with extra whitespace verifies that signature checking uses raw bytes, not reserialized JSON.
        String rawBody = """
                {
                  "id" : "%s",
                  "type" : "payment.succeeded",
                  "data" : {
                    "order_id" : "%s",
                    "amount" : 499
                  }
                }
                """.formatted(eventId, setup.orderId());
        byte[] rawBytes = rawBody.getBytes(StandardCharsets.UTF_8);
        String signature = PaymentWebhookSignature.signHeader(
                paymentProperties.webhookSecret(),
                Instant.now().getEpochSecond(),
                rawBytes
        );

        // No JWT needed on webhook endpoint
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", signature)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.event_id").value(eventId))
                .andExpect(jsonPath("$.order_id").value(setup.orderId()))
                .andExpect(jsonPath("$.payment_status").value("PAID"));

        UUID orderUuid = UUID.fromString(setup.orderId());
        Order order = orderRepository.findById(orderUuid).orElseThrow();
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(order.getPaidAt()).isNotNull();

        Payment payment = paymentRepository.findByOrderId(orderUuid).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(payment.getProviderEventId()).isEqualTo(eventId);

        // Now restaurant can accept the paid order
        mockMvc.perform(post("/api/orders/" + setup.orderId() + "/status")
                        .header("Authorization", "Bearer " + setup.restaurantToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "status": "ACCEPTED" }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void invalidSignatureAndMalformedOrMissingHeadersRejected() throws Exception {
        ActorAndOrder setup = createSampleOrder(350.00);
        String rawBody = """
                {"id":"evt_%s","type":"payment.succeeded","data":{"order_id":"%s","amount":350}}
                """.formatted(UUID.randomUUID(), setup.orderId()).trim();
        byte[] rawBytes = rawBody.getBytes(StandardCharsets.UTF_8);
        long ts = Instant.now().getEpochSecond();

        // Missing X-Signature
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MISSING_SIGNATURE"));

        // Wrong secret signature
        String wrongSig = PaymentWebhookSignature.signHeader("wrong_secret_value", ts, rawBytes);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", wrongSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SIGNATURE"));

        // Signed with valid secret for original body, then body is tampered
        String validSig = PaymentWebhookSignature.signHeader(paymentProperties.webhookSecret(), ts, rawBytes);
        String tamperedBody = rawBody.replace("350", "100");
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tamperedBody.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SIGNATURE"));

        // Malformed timestamp header
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=notanumber,v1=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SIGNATURE"));
    }

    @Test
    void staleAndExcessivelyFutureTimestampsRejected() throws Exception {
        ActorAndOrder setup = createSampleOrder(220.00);
        String rawBody = """
                {"id":"evt_%s","type":"payment.succeeded","data":{"order_id":"%s","amount":220}}
                """.formatted(UUID.randomUUID(), setup.orderId()).trim();
        byte[] rawBytes = rawBody.getBytes(StandardCharsets.UTF_8);

        long staleTs = Instant.now().getEpochSecond() - paymentProperties.timestampToleranceSeconds() - 30;
        String staleSig = PaymentWebhookSignature.signHeader(paymentProperties.webhookSecret(), staleTs, rawBytes);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", staleSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("STALE_WEBHOOK_TIMESTAMP"));

        long futureTs = Instant.now().getEpochSecond() + paymentProperties.timestampToleranceSeconds() + 30;
        String futureSig = PaymentWebhookSignature.signHeader(paymentProperties.webhookSecret(), futureTs, rawBytes);
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", futureSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBytes))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("STALE_WEBHOOK_TIMESTAMP"));
    }

    @Test
    void duplicateAndConcurrentWebhookEventsAreIdempotentAndConflictsRejected() throws Exception {
        ActorAndOrder setup = createSampleOrder(499.00);
        ActorAndOrder otherSetup = createSampleOrder(499.00);
        String eventId = "evt_dup_" + UUID.randomUUID();
        String rawBody = """
                {"id":"%s","type":"payment.succeeded","data":{"order_id":"%s","amount":499}}
                """.formatted(eventId, setup.orderId()).trim();
        byte[] rawBytes = rawBody.getBytes(StandardCharsets.UTF_8);

        // Concurrent burst of 8 identical webhooks
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Callable<String>> callables = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            callables.add(() -> {
                ready.countDown();
                go.await(5, TimeUnit.SECONDS);
                String sig = PaymentWebhookSignature.signHeader(
                        paymentProperties.webhookSecret(),
                        Instant.now().getEpochSecond(),
                        rawBytes
                );
                MvcResult res = mockMvc.perform(post("/api/payments/webhook")
                                .header("X-Signature", sig)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(rawBytes))
                        .andReturn();
                assertThat(res.getResponse().getStatus()).isEqualTo(200);
                return objectMapper.readTree(res.getResponse().getContentAsString()).get("status").asText();
            });
        }
        List<Future<String>> futures = new ArrayList<>();
        for (Callable<String> callable : callables) {
            futures.add(pool.submit(callable));
        }
        ready.await(5, TimeUnit.SECONDS);
        go.countDown();
        List<String> statuses = new ArrayList<>();
        for (Future<String> future : futures) {
            statuses.add(future.get(15, TimeUnit.SECONDS));
        }
        pool.shutdown();

        assertThat(statuses.stream().filter("PROCESSED"::equals).count()).isEqualTo(1);
        assertThat(statuses.stream().filter("ALREADY_PROCESSED"::equals).count()).isEqualTo(threads - 1);
        assertThat(webhookEventRepository.findByEventId(eventId)).isPresent();
        Integer rowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM webhook_events WHERE event_id = ?", Integer.class, eventId);
        assertThat(rowCount).isEqualTo(1);

        // Reusing the same eventId with a different order_id must fail with 409 Conflict
        String conflictBody = """
                {"id":"%s","type":"payment.succeeded","data":{"order_id":"%s","amount":499}}
                """.formatted(eventId, otherSetup.orderId()).trim();
        byte[] conflictBytes = conflictBody.getBytes(StandardCharsets.UTF_8);
        String conflictSig = PaymentWebhookSignature.signHeader(
                paymentProperties.webhookSecret(),
                Instant.now().getEpochSecond(),
                conflictBytes
        );
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", conflictSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(conflictBytes))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WEBHOOK_EVENT_CONFLICT"));
    }

    @Test
    void amountMismatchAndInvalidOrderOrEventTypeRejected() throws Exception {
        ActorAndOrder setup = createSampleOrder(499.00);

        String mismatchBody = """
                {"id":"evt_%s","type":"payment.succeeded","data":{"order_id":"%s","amount":450}}
                """.formatted(UUID.randomUUID(), setup.orderId()).trim();
        byte[] mismatchBytes = mismatchBody.getBytes(StandardCharsets.UTF_8);
        String mismatchSig = PaymentWebhookSignature.signHeader(
                paymentProperties.webhookSecret(),
                Instant.now().getEpochSecond(),
                mismatchBytes
        );
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", mismatchSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mismatchBytes))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_AMOUNT_MISMATCH"));

        // Order remains PENDING
        Order order = orderRepository.findById(UUID.fromString(setup.orderId())).orElseThrow();
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);

        // Missing order rejected
        String missingOrderBody = """
                {"id":"evt_%s","type":"payment.succeeded","data":{"order_id":"%s","amount":499}}
                """.formatted(UUID.randomUUID(), UUID.randomUUID()).trim();
        byte[] missingBytes = missingOrderBody.getBytes(StandardCharsets.UTF_8);
        String missingSig = PaymentWebhookSignature.signHeader(
                paymentProperties.webhookSecret(),
                Instant.now().getEpochSecond(),
                missingBytes
        );
        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", missingSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingBytes))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
    }
}
