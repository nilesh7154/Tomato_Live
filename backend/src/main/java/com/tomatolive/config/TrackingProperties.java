package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.tracking")
public record TrackingProperties(
        long emitterTimeoutMs,
        long heartbeatIntervalMs,
        double averageSpeedKmph,
        int pickupDelayMinutes,
        int prepDelayMinutes,
        int deliveryBufferMinutes
) {
    public TrackingProperties {
        if (emitterTimeoutMs <= 0) {
            emitterTimeoutMs = 1_800_000L;
        }
        if (heartbeatIntervalMs <= 0) {
            heartbeatIntervalMs = 15_000L;
        }
        if (averageSpeedKmph <= 0) {
            averageSpeedKmph = 25.0;
        }
        if (pickupDelayMinutes < 0) {
            pickupDelayMinutes = 4;
        }
        if (prepDelayMinutes < 0) {
            prepDelayMinutes = 8;
        }
        if (deliveryBufferMinutes < 0) {
            deliveryBufferMinutes = 2;
        }
    }
}
