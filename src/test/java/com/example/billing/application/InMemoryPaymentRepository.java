package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * In-memory PaymentRepository for fast unit tests.
 */
public final class InMemoryPaymentRepository implements PaymentRepository {

    private final Map<String, Payment> rows = new LinkedHashMap<>();
    private boolean forceInsertRace;
    private Payment racedPaymentToReturn;
    private boolean forceTransitionAlreadyClosed;
    private int forUpdateCalls;

    @Override
    public Optional<Payment> findById(String id) {
        return Optional.ofNullable(rows.get(id));
    }

    @Override
    public Optional<Payment> findByIdForUpdate(String id) {
        forUpdateCalls++;
        return findById(id);
    }

    @Override
    public Optional<Payment> findByIdempotencyKey(String invoiceId, String idempotencyKey) {
        return rows.values().stream()
                .filter(p -> p.invoiceId().equals(invoiceId) && p.idempotencyKey().equals(idempotencyKey))
                .findFirst();
    }

    @Override
    public Optional<Payment> findPendingByInvoiceId(String invoiceId) {
        return rows.values().stream()
                .filter(p -> p.invoiceId().equals(invoiceId) && p.status() == PaymentStatus.PENDING)
                .findFirst();
    }

    @Override
    public List<Payment> findByInvoiceId(String invoiceId) {
        return rows.values().stream()
                .filter(p -> p.invoiceId().equals(invoiceId))
                .toList();
    }

    @Override
    public List<Payment> findStuckPending(Instant cutoff, int limit) {
        return rows.values().stream()
                .filter(p -> p.status() == PaymentStatus.PENDING && !p.createdAt().isAfter(cutoff))
                .limit(limit)
                .toList();
    }

    @Override
    public boolean insertIfAbsent(Payment payment) {
        if (forceInsertRace) {
            if (racedPaymentToReturn != null) {
                rows.put(racedPaymentToReturn.id(), racedPaymentToReturn);
            }
            return false;
        }
        if (findByIdempotencyKey(payment.invoiceId(), payment.idempotencyKey()).isPresent()) {
            return false;
        }
        rows.put(payment.id(), payment);
        return true;
    }

    @Override
    public boolean transitionFromPending(Payment payment) {
        Payment current = rows.get(payment.id());
        if (forceTransitionAlreadyClosed || current == null || current.status() != PaymentStatus.PENDING) {
            return false;
        }
        rows.put(payment.id(), payment);
        return true;
    }

    @Override
    public void updateRefundProgress(Payment payment) {
        rows.put(payment.id(), payment);
    }

    public void putDirect(Payment payment) {
        rows.put(payment.id(), payment);
    }

    public void simulateInsertRace(Payment winner) {
        this.forceInsertRace = true;
        this.racedPaymentToReturn = winner;
    }

    public void clearInsertRace() {
        this.forceInsertRace = false;
        this.racedPaymentToReturn = null;
    }

    public void setForceTransitionAlreadyClosed(boolean value) {
        this.forceTransitionAlreadyClosed = value;
    }

    public int forUpdateCalls() {
        return forUpdateCalls;
    }
}
