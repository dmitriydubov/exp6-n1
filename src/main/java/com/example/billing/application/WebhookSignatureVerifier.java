package com.example.billing.application;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Verifies HMAC-SHA256 webhook signatures and timestamp tolerance over raw request bytes.
 */
public class WebhookSignatureVerifier {

    private static final int MAX_HEADER_LENGTH = 152;
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Pattern HEADER_PATTERN = Pattern.compile("^t=([0-9]{1,18}),v1=([^,\\s]{1,128})$");

    private final String webhookSecret;
    private final Duration signatureTolerance;
    private final Clock clock;

    public WebhookSignatureVerifier(String webhookSecret, Duration signatureTolerance, Clock clock) {
        this.webhookSecret = webhookSecret;
        this.signatureTolerance = signatureTolerance;
        this.clock = clock;
    }

    public void verify(String signatureHeader, byte[] rawBody) {
        Matcher matcher = matchHeader(signatureHeader);
        String timestampText = matcher.group(1);
        String providedSignature = matcher.group(2);
        verifyFreshness(Long.parseLong(timestampText));
        String expected = computeHexHmac(timestampText, rawBody);
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = providedSignature.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw BillingException.unauthorized("INVALID_SIGNATURE", "v1");
        }
    }

    private static Matcher matchHeader(String signatureHeader) {
        if (!isBoundedHeader(signatureHeader)) {
            throw BillingException.unauthorized("INVALID_SIGNATURE", "Gateway-Signature");
        }
        Matcher matcher = HEADER_PATTERN.matcher(signatureHeader);
        if (!matcher.matches()) {
            throw BillingException.unauthorized("INVALID_SIGNATURE", "Gateway-Signature");
        }
        return matcher;
    }

    private static boolean isBoundedHeader(String signatureHeader) {
        return signatureHeader != null && signatureHeader.length() <= MAX_HEADER_LENGTH;
    }

    private void verifyFreshness(long timestampSeconds) {
        Instant now = clock.instant();
        Duration age = Duration.ofSeconds(timestampSeconds - now.getEpochSecond(), -now.getNano()).abs();
        if (age.compareTo(signatureTolerance) > 0) {
            throw BillingException.unauthorized("STALE_SIGNATURE", "t");
        }
    }

    private String computeHexHmac(String timestampText, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            mac.update(timestampText.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            return HexFormat.of().formatHex(mac.doFinal(rawBody));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }
}
