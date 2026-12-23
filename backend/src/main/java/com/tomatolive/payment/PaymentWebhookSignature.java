package com.tomatolive.payment;

import com.tomatolive.common.exception.UnauthorizedException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class PaymentWebhookSignature {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private PaymentWebhookSignature() {
    }

    public static String signHeader(String secret, long timestampSeconds, byte[] rawBody) {
        byte[] expectedDigest = computeHmac(secret, timestampSeconds, rawBody);
        return "t=" + timestampSeconds + ",v1=" + HexFormat.of().formatHex(expectedDigest);
    }

    public static ParsedSignature parseHeader(String header) {
        if (header == null || header.isBlank()) {
            throw new UnauthorizedException("MISSING_SIGNATURE", "Missing X-Signature header");
        }

        Long timestamp = null;
        String v1Hex = null;
        String[] parts = header.split(",");
        for (String part : parts) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq == trimmed.length() - 1) {
                throw new UnauthorizedException("INVALID_SIGNATURE", "Malformed X-Signature header");
            }
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(value);
                    if (timestamp <= 0) {
                        throw new UnauthorizedException("INVALID_SIGNATURE", "Invalid webhook timestamp");
                    }
                } catch (NumberFormatException ex) {
                    throw new UnauthorizedException("INVALID_SIGNATURE", "Malformed webhook timestamp");
                }
            } else if ("v1".equals(key)) {
                v1Hex = value;
            }
        }

        if (timestamp == null || v1Hex == null || v1Hex.length() != 64) {
            throw new UnauthorizedException("INVALID_SIGNATURE", "Malformed X-Signature header components");
        }

        byte[] signatureBytes;
        try {
            signatureBytes = HexFormat.of().parseHex(v1Hex);
        } catch (IllegalArgumentException ex) {
            throw new UnauthorizedException("INVALID_SIGNATURE", "Invalid hex signature");
        }
        return new ParsedSignature(timestamp, signatureBytes);
    }

    public static boolean verify(String secret, long timestampSeconds, byte[] rawBody, byte[] providedSignature) {
        byte[] expected = computeHmac(secret, timestampSeconds, rawBody);
        return MessageDigest.isEqual(expected, providedSignature);
    }

    private static byte[] computeHmac(String secret, long timestampSeconds, byte[] rawBody) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("Payment webhook secret is not configured");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            byte[] prefix = (timestampSeconds + ".").getBytes(StandardCharsets.UTF_8);
            mac.update(prefix);
            mac.update(rawBody);
            return mac.doFinal();
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Failed to initialize HMAC-SHA256", ex);
        }
    }

    public record ParsedSignature(long timestampSeconds, byte[] v1Bytes) {
    }
}
