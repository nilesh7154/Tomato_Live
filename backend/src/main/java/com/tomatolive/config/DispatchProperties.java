package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.dispatch")
public record DispatchProperties(
        long offerTtlSeconds,
        long outboxPollIntervalMs,
        int outboxBatchSize,
        long outboxLeaseSeconds,
        int outboxMaxRetries,
        long outboxConfirmTimeoutMs,
        long expirationPollIntervalMs,
        long retryDelayMs,
        int maxDispatchAttempts,
        double searchRadiusKm,
        double expandedSearchRadiusKm,
        int candidateLimit
) {
    public DispatchProperties {
        if (offerTtlSeconds <= 0) {
            offerTtlSeconds = 30L;
        }
        if (outboxPollIntervalMs <= 0) {
            outboxPollIntervalMs = 500L;
        }
        if (outboxBatchSize <= 0) {
            outboxBatchSize = 50;
        }
        if (outboxLeaseSeconds <= 0) {
            outboxLeaseSeconds = 15L;
        }
        if (outboxMaxRetries <= 0) {
            outboxMaxRetries = 10;
        }
        if (outboxConfirmTimeoutMs <= 0) {
            outboxConfirmTimeoutMs = 5000L;
        }
        if (expirationPollIntervalMs <= 0) {
            expirationPollIntervalMs = 2000L;
        }
        if (retryDelayMs <= 0) {
            retryDelayMs = 2000L;
        }
        if (maxDispatchAttempts <= 0) {
            maxDispatchAttempts = 10;
        }
        if (searchRadiusKm <= 0) {
            searchRadiusKm = 5.0;
        }
        if (expandedSearchRadiusKm <= 0) {
            expandedSearchRadiusKm = 12.0;
        }
        if (candidateLimit <= 0) {
            candidateLimit = 25;
        }
    }
}
