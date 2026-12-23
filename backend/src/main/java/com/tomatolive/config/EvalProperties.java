package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.eval")
public record EvalProperties(
        boolean enabled,
        int maxRiders,
        int maxRestaurants,
        int maxCustomers,
        int maxRiderCapacity
) {
    public EvalProperties {
        if (maxRiders <= 0) {
            maxRiders = 1000;
        }
        if (maxRestaurants <= 0) {
            maxRestaurants = 500;
        }
        if (maxCustomers <= 0) {
            maxCustomers = 2000;
        }
        if (maxRiderCapacity <= 0) {
            maxRiderCapacity = 10;
        }
    }
}
