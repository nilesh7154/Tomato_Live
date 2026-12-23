package com.tomatolive.payment;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentWebhookPayload(
        @NotBlank @Size(max = 128) String id,
        @NotBlank @Size(max = 64) String type,
        @NotNull @Valid PaymentData data
) {
    public record PaymentData(
            @NotNull @JsonProperty("order_id") UUID orderId,
            @NotNull @DecimalMin("0.01") BigDecimal amount
    ) {
    }
}
