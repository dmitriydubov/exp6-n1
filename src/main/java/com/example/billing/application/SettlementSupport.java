package com.example.billing.application;

import java.util.Optional;
import java.util.function.Function;

/**
 * Shared lookup and conditional-update helpers for payment and refund transactional steps.
 */
final class SettlementSupport {

    record LockedPair<P, C>(P parent, C child) {
    }

    private SettlementSupport() {
    }

    static <T> T requireFound(Optional<T> found, String id) {
        return found.orElseThrow(() -> BillingException.notFound(id));
    }

    static <P, C> LockedPair<P, C> lockPair(
            Optional<P> parent, String parentId, Optional<C> child, String childId) {
        return new LockedPair<>(requireFound(parent, parentId), requireFound(child, childId));
    }

    static <T> T appliedOrReload(boolean applied, T updated, Function<String, Optional<T>> loader, String id) {
        return applied ? updated : requireFound(loader.apply(id), id);
    }
}
