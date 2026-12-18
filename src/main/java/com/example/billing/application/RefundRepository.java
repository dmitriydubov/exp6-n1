package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RefundRepository {

    Optional<Refund> findById(String id);

    Optional<Refund> findByPaymentAndKey(String paymentId, String idempotencyKey);

    List<Refund> findByPayment(String paymentId);

    List<Refund> findStuckPending(Instant cutoff, int limit);

    Money sumPendingAmountByPayment(String paymentId);

    boolean insertIfAbsent(Refund refund);

    boolean resolveFromPending(Refund updated);
}
