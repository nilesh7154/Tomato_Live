package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.location")
public record LocationProperties(
        long offlineThresholdSeconds,
        double defaultSearchRadiusKm,
        double maxSearchRadiusKm,
        long hashTtlSeconds
) {
    public LocationProperties {
        if (offlineThresholdSeconds <= 0) {
            offlineThresholdSeconds = 60L;
        }
        if (defaultSearchRadiusKm <= 0) {
            defaultSearchRadiusKm = 5.0;
        }
        if (maxSearchRadiusKm <= 0) {
            maxSearchRadiusKm = 15.0;
        }
        if (hashTtlSeconds <= 0) {
            hashTtlSeconds = 3600L;
        }
    }
}
