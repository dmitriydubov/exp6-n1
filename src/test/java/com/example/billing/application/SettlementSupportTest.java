package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SettlementSupportTest {

    @Test
    @DisplayName("AC-37: appliedOrReload skips loader when applied and reloads when already closed")
    void skipsLoaderWhenAppliedAndReloadsOtherwise() {
        AtomicInteger loads = new AtomicInteger();
        String kept = SettlementSupport.appliedOrReload(true, "updated", id -> {
            loads.incrementAndGet();
            return Optional.of("reloaded");
        }, "p-1");
        assertEquals("updated", kept);
        assertEquals(0, loads.get());

        String reloaded = SettlementSupport.appliedOrReload(false, "updated", id -> {
            loads.incrementAndGet();
            return Optional.of("reloaded");
        }, "p-1");
        assertEquals("reloaded", reloaded);
        assertEquals(1, loads.get());

        BillingException missing = assertThrows(BillingException.class,
                () -> SettlementSupport.appliedOrReload(false, "updated", id -> Optional.empty(), "p-missing"));
        assertEquals(BillingException.Kind.NOT_FOUND, missing.kind());
        assertEquals("p-missing", missing.detail());
    }
}
