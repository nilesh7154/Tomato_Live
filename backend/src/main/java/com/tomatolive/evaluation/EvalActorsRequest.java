package com.tomatolive.evaluation;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record EvalActorsRequest(
        @NotNull @Min(0) Integer riders,
        @NotNull @Min(0) Integer restaurants,
        @NotNull @Min(0) Integer customers,
        @NotNull @Valid NearPoint near,
        @JsonProperty("rider_capacity") @Min(1) Integer riderCapacity
) {
    public record NearPoint(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng
    ) {
    }
}
