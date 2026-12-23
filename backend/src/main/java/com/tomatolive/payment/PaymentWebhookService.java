package com.tomatolive.payment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.common.exception.UnauthorizedException;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.config.PaymentProperties;
import com.tomatolive.order.Order;
import com.tomatolive.order.OrderRepository;
import com.tomatolive.order.OrderStatus;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@Service
public class PaymentWebhookService {

    private static final String EVENT_PAYMENT_SUCCEEDED = "payment.succeeded";
    private static final String EVENT_PAYMENT_FAILED = "payment.failed";

    private final PaymentProperties paymentProperties;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final WebhookEventRepository webhookEventRepository;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public PaymentWebhookService(
            PaymentProperties paymentProperties,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            WebhookEventRepository webhookEventRepository,
            ObjectMapper objectMapper,
            Validator validator,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.paymentProperties = paymentProperties;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.webhookEventRepository = webhookEventRepository;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Transactional
    public PaymentWebhookResponse processWebhook(String signatureHeader, byte[] rawBodyBytes) {
        byte[] bodyBytes = rawBodyBytes != null ? rawBodyBytes : new byte[0];
        verifySignatureAndTimestamp(signatureHeader, bodyBytes);

        PaymentWebhookPayload payload = parseAndValidatePayload(bodyBytes);
        String eventId = payload.id().trim();
        String eventType = payload.type().trim();
        if (!EVENT_PAYMENT_SUCCEEDED.equals(eventType) && !EVENT_PAYMENT_FAILED.equals(eventType)) {
            meterRegistry.counter("tomatolive.payments.webhook.rejected", "reason", "unsupported_type").increment();
            throw new BadRequestException("UNSUPPORTED_EVENT_TYPE", "Unsupported webhook event type: " + eventType);
        }

        UUID orderId = payload.data().orderId();
        BigDecimal normalizedAmount = payload.data().amount().setScale(2, RoundingMode.HALF_UP);

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> {
                    meterRegistry.counter("tomatolive.payments.webhook.rejected", "reason", "order_not_found").increment();
                    return new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found for payment webhook");
                });

        BigDecimal expectedAmount = order.getTotalAmount().setScale(2, RoundingMode.HALF_UP);
        if (normalizedAmount.compareTo(expectedAmount) != 0) {
            meterRegistry.counter("tomatolive.payments.webhook.rejected", "reason", "amount_mismatch").increment();
            throw new BadRequestException("PAYMENT_AMOUNT_MISMATCH",
                    "Webhook amount " + normalizedAmount + " does not match order total " + expectedAmount);
        }

        String payloadHash = HashUtils.sha256Hex(eventType + "|" + orderId + "|" + normalizedAmount.toPlainString());
        Instant now = clock.instant();

        int claimed = webhookEventRepository.tryClaimEvent(
                UUID.randomUUID(),
                eventId,
                eventType,
                orderId,
                normalizedAmount,
                payloadHash,
                "PROCESSED",
                now,
                now
        );

        if (claimed == 0) {
            WebhookEvent existing = webhookEventRepository.findByEventId(eventId)
                    .orElseThrow(() -> new ConflictException("WEBHOOK_EVENT_CONFLICT", "Webhook event conflict"));
            if (!existing.getPayloadHash().equals(payloadHash)) {
                meterRegistry.counter("tomatolive.payments.webhook.rejected", "reason", "event_conflict").increment();
                throw new ConflictException("WEBHOOK_EVENT_CONFLICT",
                        "Webhook event id reused with different payload");
            }
            meterRegistry.counter("tomatolive.payments.webhook.duplicate").increment();
            return new PaymentWebhookResponse("ALREADY_PROCESSED", eventId, orderId, order.getPaymentStatus());
        }

        Payment payment = paymentRepository.findByOrderId(orderId)
                .orElseGet(() -> new Payment(UUID.randomUUID(), orderId, expectedAmount, order.getCurrency(), now));

        if (EVENT_PAYMENT_SUCCEEDED.equals(eventType)) {
            if (order.getStatus() == OrderStatus.CANCELLED) {
                throw new ConflictException("ORDER_CANCELLED", "Cannot mark cancelled order as paid");
            }
            if (order.getPaymentStatus() == PaymentStatus.PAID) {
                throw new ConflictException("ORDER_ALREADY_PAID", "Order is already paid via a different event");
            }
            order.markPaid(now);
            payment.markSucceeded(eventId, now);
        } else {
            if (order.getPaymentStatus() == PaymentStatus.PENDING) {
                order.markPaymentFailed(now);
                payment.markFailed(eventId, now);
            }
        }

        orderRepository.save(order);
        paymentRepository.save(payment);
        meterRegistry.counter("tomatolive.payments.webhook.processed", "type", eventType).increment();

        return new PaymentWebhookResponse("PROCESSED", eventId, orderId, order.getPaymentStatus());
    }

    private void verifySignatureAndTimestamp(String signatureHeader, byte[] rawBodyBytes) {
        PaymentWebhookSignature.ParsedSignature parsed;
        try {
            parsed = PaymentWebhookSignature.parseHeader(signatureHeader);
        } catch (UnauthorizedException ex) {
            meterRegistry.counter("tomatolive.payments.webhook.rejected", "reason", "invalid_header").increment();
            throw ex;
        }

        long nowEpochSeconds = clock.instant().getEpochSecond();
        long drift = Math.abs(nowEpochSeconds - parsed.timestampSeconds());
        if (drift > paymentProperties.timestampToleranceSeconds()) {
            meterRegistry.counter("tomatolive.payments.webhook.rejected", "reason", "stale_timestamp").increment();
            throw new UnauthorizedException("STALE_WEBHOOK_TIMESTAMP",
                    "Webhook timestamp outside allowed tolerance window");
        }

        if (!PaymentWebhookSignature.verify(
                paymentProperties.webhookSecret(),
                parsed.timestampSeconds(),
                rawBodyBytes,
                parsed.v1Bytes()
        )) {
            meterRegistry.counter("tomatolive.payments.webhook.rejected", "reason", "signature_mismatch").increment();
            throw new UnauthorizedException("INVALID_SIGNATURE", "Webhook signature verification failed");
        }
    }

    private PaymentWebhookPayload parseAndValidatePayload(byte[] bodyBytes) {
        if (bodyBytes.length == 0) {
            throw new BadRequestException("MALFORMED_JSON", "Empty webhook payload");
        }
        String json = new String(bodyBytes, StandardCharsets.UTF_8);
        PaymentWebhookPayload payload;
        try {
            payload = objectMapper.readValue(json, PaymentWebhookPayload.class);
        } catch (JsonProcessingException ex) {
            throw new BadRequestException("INVALID_WEBHOOK_PAYLOAD", "Invalid webhook JSON structure or UUID format");
        }

        Set<ConstraintViolation<PaymentWebhookPayload>> violations = validator.validate(payload);
        if (!violations.isEmpty()) {
            String message = violations.iterator().next().getMessage();
            throw new BadRequestException("VALIDATION_ERROR", "Webhook payload validation failed: " + message);
        }
        return payload;
    }
}
