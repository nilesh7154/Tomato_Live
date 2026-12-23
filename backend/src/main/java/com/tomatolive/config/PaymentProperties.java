package com.tomatolive.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.payment")
public record PaymentProperties(
        String webhookSecret,
        long timestampToleranceSeconds
) {
    public PaymentProperties {
        if (timestampToleranceSeconds <= 0) {
            timestampToleranceSeconds = 300L;
        }
    }
}
