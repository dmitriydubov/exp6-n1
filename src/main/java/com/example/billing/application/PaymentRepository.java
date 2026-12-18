package com.example.billing.application;

import com.example.billing.domain.Payment;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository {

    Optional<Payment> findById(String id);

    Optional<Payment> findByIdForUpdate(String id);

    Optional<Payment> findByIdempotencyKey(String invoiceId, String idempotencyKey);

    Optional<Payment> findPendingByInvoiceId(String invoiceId);

    List<Payment> findByInvoiceId(String invoiceId);

    List<Payment> findStuckPending(Instant cutoff, int limit);

    boolean insertIfAbsent(Payment payment);

    boolean transitionFromPending(Payment payment);

    void updateRefundProgress(Payment payment);
}
