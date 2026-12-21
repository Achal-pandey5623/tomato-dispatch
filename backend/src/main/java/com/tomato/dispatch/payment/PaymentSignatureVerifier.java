package com.tomato.dispatch.payment;

import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.config.TomatoProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;

@Component
public class PaymentSignatureVerifier {

    private static final String HMAC_ALGO = "HmacSHA256";

    private final TomatoProperties properties;
    private final Clock clock;

    public PaymentSignatureVerifier(TomatoProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public void verify(String signatureHeader, byte[] rawBody) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw AppException.unauthorized("MISSING_SIGNATURE", "X-Signature header is required");
        }

        String timestamp = null;
        String providedV1 = null;

        for (String part : signatureHeader.split(",")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String key = trimmed.substring(0, eq).trim();
            String val = trimmed.substring(eq + 1).trim();
            if ("t".equals(key)) {
                timestamp = val;
            } else if ("v1".equals(key)) {
                providedV1 = val.toLowerCase();
            }
        }

        if (timestamp == null || providedV1 == null || providedV1.isBlank()) {
            throw AppException.unauthorized("INVALID_SIGNATURE_FORMAT", "X-Signature must contain t=<unix> and v1=<hex>");
        }

        long tsSeconds;
        try {
            tsSeconds = Long.parseLong(timestamp);
        } catch (NumberFormatException ex) {
            throw AppException.unauthorized("INVALID_SIGNATURE_TIMESTAMP", "Signature timestamp must be unix seconds");
        }

        long tolerance = properties.getPayments().getWebhookToleranceSeconds();
        if (tolerance > 0) {
            long nowSeconds = clock.instant().getEpochSecond();
            if (Math.abs(nowSeconds - tsSeconds) > tolerance) {
                throw AppException.unauthorized("SIGNATURE_EXPIRED", "Webhook signature timestamp is outside tolerance window");
            }
        }

        String secret = properties.getPayments().getWebhookSecret();
        String expectedV1 = computeSignature(secret, timestamp, rawBody);

        if (!MessageDigest.isEqual(
                expectedV1.getBytes(StandardCharsets.UTF_8),
                providedV1.getBytes(StandardCharsets.UTF_8))) {
            throw AppException.unauthorized("INVALID_SIGNATURE", "Webhook signature verification failed");
        }
    }

    public static String computeSignature(String secret, String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGO));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }
}
