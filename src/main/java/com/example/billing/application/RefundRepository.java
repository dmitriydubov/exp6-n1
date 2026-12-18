package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RefundRepository {

    Optional<Refund> findById(String id);

    Optional<Refund> findByIdempotencyKey(String paymentId, String idempotencyKey);

    List<Refund> findByPaymentId(String paymentId);

    Money sumPendingAmountByPaymentId(String paymentId);

    List<Refund> findStuckPending(Instant cutoff, int limit);

    boolean insertIfAbsent(Refund refund);

    boolean transitionFromPending(Refund refund);
}
