package com.tomatolive.order;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record CreateOrderRequest(
        @NotNull
        @JsonProperty("restaurant_id")
        @JsonAlias("restaurantId")
        UUID restaurantId,

        @NotEmpty
        @Valid
        List<OrderItemRequest> items,

        @DecimalMin(value = "0.01", message = "total must be greater than zero")
        BigDecimal total,

        @JsonProperty("delivery_lat")
        @JsonAlias("deliveryLat")
        @DecimalMin("-90.0")
        @DecimalMax("90.0")
        Double deliveryLat,

        @JsonProperty("delivery_lng")
        @JsonAlias("deliveryLng")
        @DecimalMin("-180.0")
        @DecimalMax("180.0")
        Double deliveryLng,

        @JsonProperty("delivery_address")
        @JsonAlias("deliveryAddress")
        @Size(max = 500)
        String deliveryAddress
) {
    public record OrderItemRequest(
            @NotBlank
            @Size(max = 200)
            @JsonProperty("item_name")
            @JsonAlias({"name", "itemName"})
            String itemName,

            @NotNull
            @Min(1)
            Integer quantity,

            @NotNull
            @DecimalMin("0.00")
            @JsonProperty("unit_price")
            @JsonAlias({"unitPrice", "price"})
            BigDecimal unitPrice
    ) {
    }
}
