package com.tomatolive.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record RiderOffersResponse(
        List<OfferView> offers
) {
    public record OfferView(
            @JsonProperty("offer_id") String offerId,
            @JsonProperty("order_id") String orderId
    ) {
    }
}
