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
 * Verifies Gateway-Signature HMAC-SHA256 headers and timestamp freshness over raw webhook payloads.
 */
public class WebhookSignatureVerifier {

    private static final String HEADER_NAME = "Gateway-Signature";
    private static final String HMAC_ALGO = "HmacSHA256";
    private static final Pattern HEADER_PATTERN = Pattern.compile("^t=([0-9]{1,18}),v1=([^,\\s]{1,128})$");

    private final byte[] secretBytes;
    private final Duration tolerance;
    private final Clock clock;

    public WebhookSignatureVerifier(String secret, Duration tolerance, Clock clock) {
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        this.tolerance = tolerance;
        this.clock = clock;
    }

    public void verify(String header, byte[] rawBody) {
        Matcher matcher = matchHeader(header);
        verifyFreshness(Long.parseLong(matcher.group(1)));
        verifyHmac(matcher.group(1), matcher.group(2), rawBody);
    }

    private static Matcher matchHeader(String header) {
        if (header == null) {
            throw BillingException.unauthorized("INVALID_SIGNATURE", HEADER_NAME);
        }
        Matcher matcher = HEADER_PATTERN.matcher(header);
        if (!matcher.matches()) {
            throw BillingException.unauthorized("INVALID_SIGNATURE", HEADER_NAME);
        }
        return matcher;
    }

    private void verifyFreshness(long timestampSeconds) {
        Instant now = clock.instant();
        Duration delta = Duration.ofSeconds(now.getEpochSecond() - timestampSeconds, now.getNano()).abs();
        if (delta.compareTo(tolerance) > 0) {
            throw BillingException.unauthorized("STALE_SIGNATURE", "t");
        }
    }

    private void verifyHmac(String timestampText, String providedSig, byte[] body) {
        byte[] expected = computeHex(timestampText, body).getBytes(StandardCharsets.UTF_8);
        byte[] actual = providedSig.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, actual)) {
            throw BillingException.unauthorized("INVALID_SIGNATURE", "v1");
        }
    }

    public String computeHex(String timestampText, byte[] body) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGO));
            mac.update(timestampText.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }
}
