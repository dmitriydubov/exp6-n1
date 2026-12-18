package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class WebhookSignatureVerifierTest {

    private static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");
    private static final String SECRET = "local-dev-secret";
    private static final String VECTOR_BODY =
            "{\"eventId\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_1\","
            + "\"merchantReference\":\"pay-1\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}";
    private static final String VECTOR_V1 =
            "d453ef16060432e0a868a51533d1470ffe5ead7d75d6c9288fefd477a508e01e";

    @Test
    @DisplayName("AC-15: verifies exact example HMAC vector and rejects mutated v1 or body")
    @Tag("risk-time")
    void verifiesExampleVectorAndRawBytes() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                SECRET, Duration.ofMinutes(5), Clock.fixed(T0, ZoneOffset.UTC));
        byte[] raw = VECTOR_BODY.getBytes(StandardCharsets.UTF_8);

        assertDoesNotThrow(() -> verifier.verify("t=1804680000,v1=" + VECTOR_V1, raw));

        String mutatedV1 = "e" + VECTOR_V1.substring(1);
        assertUnauthorized(() -> verifier.verify("t=1804680000,v1=" + mutatedV1, raw), "INVALID_SIGNATURE", "v1");
        assertUnauthorized(() -> verifier.verify("t=1804680000,v1=" + VECTOR_V1.toUpperCase(Locale.ROOT), raw),
                "INVALID_SIGNATURE", "v1");

        byte[] alteredBody = (VECTOR_BODY + " ").getBytes(StandardCharsets.UTF_8);
        assertUnauthorized(() -> verifier.verify("t=1804680000,v1=" + VECTOR_V1, alteredBody), "INVALID_SIGNATURE", "v1");
    }

    @Test
    @DisplayName("AC-14, AC-41: enforces header syntax, tolerance boundaries, and never leaks secret or header")
    @Tag("risk-input-cost")
    @Tag("risk-time")
    void enforcesHeaderSyntaxToleranceAndNoLeakage(CapturedOutput output) throws Exception {
        String customSecret = "super-secret-value-xyz";
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                customSecret, Duration.ofMinutes(5), Clock.fixed(T0, ZoneOffset.UTC));
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        assertUnauthorized(() -> verifier.verify(null, body), "INVALID_SIGNATURE", "Gateway-Signature");
        assertUnauthorized(() -> verifier.verify("garbage", body), "INVALID_SIGNATURE", "Gateway-Signature");
        assertUnauthorized(() -> verifier.verify("t=abc,v1=deadbeef", body), "INVALID_SIGNATURE", "Gateway-Signature");
        assertUnauthorized(() -> verifier.verify("v1=deadbeef,t=1804680000", body), "INVALID_SIGNATURE", "Gateway-Signature");
        assertUnauthorized(() -> verifier.verify("t=1804680000", body), "INVALID_SIGNATURE", "Gateway-Signature");
        assertUnauthorized(() -> verifier.verify("t=1804680000,v1=", body), "INVALID_SIGNATURE", "Gateway-Signature");
        assertUnauthorized(() -> verifier.verify("t=1804680000, v1=deadbeef", body), "INVALID_SIGNATURE", "Gateway-Signature");

        long startNanos = System.nanoTime();
        String hugeHeader = "t=1804680000,v1=" + "a".repeat(4000);
        assertUnauthorized(() -> verifier.verify(hugeHeader, body), "INVALID_SIGNATURE", "Gateway-Signature");
        assertTrue(Duration.ofNanos(System.nanoTime() - startNanos).toMillis() < 1000L);

        String maxLenHeader = "t=" + "9".repeat(18) + ",v1=" + "a".repeat(128);
        assertEquals(152, maxLenHeader.length());
        assertUnauthorized(() -> verifier.verify(maxLenHeader, body), "STALE_SIGNATURE", "t");
        assertUnauthorized(() -> verifier.verify("t=1804679699,v1=wrong", body), "STALE_SIGNATURE", "t");
        assertUnauthorized(() -> verifier.verify("t=1804680301,v1=wrong", body), "STALE_SIGNATURE", "t");

        String lowerEdgeHeader = sign(customSecret, 1804679700L, body);
        assertDoesNotThrow(() -> verifier.verify(lowerEdgeHeader, body));
        assertDoesNotThrow(() -> verifier.verify(sign(customSecret, 1804680300L, body), body));

        WebhookSignatureVerifier halfSecLater = new WebhookSignatureVerifier(
                customSecret, Duration.ofMinutes(5), Clock.fixed(T0.plusMillis(500), ZoneOffset.UTC));
        assertUnauthorized(() -> halfSecLater.verify(lowerEdgeHeader, body), "STALE_SIGNATURE", "t");

        String wrongSecretHeader = sign("wrong-secret", 1804680000L, body);
        BillingException mismatch = assertUnauthorized(
                () -> verifier.verify(wrongSecretHeader, body), "INVALID_SIGNATURE", "v1");
        assertFalse(mismatch.getMessage().contains(customSecret));
        assertFalse(mismatch.getMessage().contains(wrongSecretHeader));
        assertFalse(output.getAll().contains(customSecret));
        assertFalse(output.getAll().contains(wrongSecretHeader));
    }

    private static BillingException assertUnauthorized(Runnable call, String code, String detail) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(BillingException.Kind.UNAUTHORIZED, ex.kind());
        assertEquals(code, ex.code());
        assertEquals(detail, ex.detail());
        return ex;
    }

    private static String sign(String secret, long ts, byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update(Long.toString(ts).getBytes(StandardCharsets.UTF_8));
        mac.update((byte) '.');
        return "t=" + ts + ",v1=" + HexFormat.of().formatHex(mac.doFinal(body));
    }
}
