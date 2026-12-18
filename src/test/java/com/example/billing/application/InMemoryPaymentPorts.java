package com.example.billing.application;

import com.example.billing.domain.GatewayWebhookEvent;
import com.example.billing.domain.Money;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory persistence ports for payments, refunds, outbox events, and webhook events.
 */
public final class InMemoryPaymentPorts {

    private final AtomicLong seqGen = new AtomicLong(1L);
    private final Map<String, Payment> paymentMap = new LinkedHashMap<>();
    private final Map<String, Refund> refundMap = new LinkedHashMap<>();
    private final List<OutboxEvent> outboxList = new ArrayList<>();
    private final Map<String, GatewayWebhookEvent> gatewayEventMap = new LinkedHashMap<>();

    private boolean rejectNextPaymentConditionalUpdate;
    private Payment concurrentFinalPayment;
    private boolean rejectNextRefundConditionalUpdate;
    private Refund concurrentFinalRefund;
    private boolean failPaymentInsertIfAbsent;
    private Payment racedPayment;
    private boolean failRefundInsertIfAbsent;
    private Refund racedRefund;

    public void simulatePaymentAlreadyClosed(Payment closedState) {
        this.rejectNextPaymentConditionalUpdate = true;
        this.concurrentFinalPayment = closedState;
    }

    public void simulateRefundAlreadyClosed(Refund closedState) {
        this.rejectNextRefundConditionalUpdate = true;
        this.concurrentFinalRefund = closedState;
    }

    public void simulatePaymentInsertRace(Payment winner) {
        this.failPaymentInsertIfAbsent = true;
        this.racedPayment = winner;
    }

    public void simulateRefundInsertRace(Refund winner) {
        this.failRefundInsertIfAbsent = true;
        this.racedRefund = winner;
    }

    public List<OutboxEvent> allOutboxEvents() {
        return List.copyOf(outboxList);
    }

    public final PaymentRepository payments = new PaymentRepository() {
        @Override
        public Optional<Payment> findById(String id) {
            return Optional.ofNullable(paymentMap.get(id));
        }

        @Override
        public Optional<Payment> findByIdForUpdate(String id) {
            return findById(id);
        }

        @Override
        public Optional<Payment> findByInvoiceAndKey(String invoiceId, String idempotencyKey) {
            return paymentMap.values().stream()
                    .filter(p -> p.invoiceId().equals(invoiceId) && p.idempotencyKey().equals(idempotencyKey))
                    .findFirst();
        }

        @Override
        public Optional<Payment> findPendingByInvoiceId(String invoiceId) {
            return paymentMap.values().stream()
                    .filter(p -> p.invoiceId().equals(invoiceId) && p.status() == PaymentStatus.PENDING)
                    .findFirst();
        }

        @Override
        public List<Payment> findByInvoice(String invoiceId) {
            return paymentMap.values().stream().filter(p -> p.invoiceId().equals(invoiceId)).toList();
        }

        @Override
        public List<Payment> findStuckPending(Instant cutoff, int limit) {
            return paymentMap.values().stream()
                    .filter(p -> p.status() == PaymentStatus.PENDING && !p.createdAt().isAfter(cutoff))
                    .limit(limit)
                    .toList();
        }

        @Override
        public boolean insertIfAbsent(Payment payment) {
            if (failPaymentInsertIfAbsent) {
                failPaymentInsertIfAbsent = false;
                if (racedPayment != null) {
                    paymentMap.put(racedPayment.id(), racedPayment);
                }
                return false;
            }
            if (findByInvoiceAndKey(payment.invoiceId(), payment.idempotencyKey()).isPresent()) {
                return false;
            }
            paymentMap.put(payment.id(), payment);
            return true;
        }

        @Override
        public boolean completeChargeFromPending(Payment updated) {
            return conditionalPaymentReplace(updated);
        }

        @Override
        public boolean resolveAsyncFromPending(Payment updated) {
            return conditionalPaymentReplace(updated);
        }

        @Override
        public void updateRefunded(Payment updated) {
            paymentMap.put(updated.id(), updated);
        }

        private boolean conditionalPaymentReplace(Payment updated) {
            if (rejectNextPaymentConditionalUpdate) {
                rejectNextPaymentConditionalUpdate = false;
                if (concurrentFinalPayment != null) {
                    paymentMap.put(concurrentFinalPayment.id(), concurrentFinalPayment);
                }
                return false;
            }
            Payment cur = paymentMap.get(updated.id());
            if (cur == null || cur.status() != PaymentStatus.PENDING) {
                return false;
            }
            paymentMap.put(updated.id(), updated);
            return true;
        }
    };

    public final RefundRepository refunds = new RefundRepository() {
        @Override
        public Optional<Refund> findById(String id) {
            return Optional.ofNullable(refundMap.get(id));
        }

        @Override
        public Optional<Refund> findByPaymentAndKey(String paymentId, String idempotencyKey) {
            return refundMap.values().stream()
                    .filter(r -> r.paymentId().equals(paymentId) && r.idempotencyKey().equals(idempotencyKey))
                    .findFirst();
        }

        @Override
        public List<Refund> findByPayment(String paymentId) {
            return refundMap.values().stream().filter(r -> r.paymentId().equals(paymentId)).toList();
        }

        @Override
        public List<Refund> findStuckPending(Instant cutoff, int limit) {
            return refundMap.values().stream()
                    .filter(r -> r.status() == RefundStatus.PENDING && !r.createdAt().isAfter(cutoff))
                    .limit(limit)
                    .toList();
        }

        @Override
        public Money sumPendingAmountByPayment(String paymentId) {
            Money sum = Money.ZERO;
            for (Refund r : refundMap.values()) {
                if (r.paymentId().equals(paymentId) && r.status() == RefundStatus.PENDING) {
                    sum = sum.add(r.amount());
                }
            }
            return sum;
        }

        @Override
        public boolean insertIfAbsent(Refund refund) {
            if (failRefundInsertIfAbsent) {
                failRefundInsertIfAbsent = false;
                if (racedRefund != null) {
                    refundMap.put(racedRefund.id(), racedRefund);
                }
                return false;
            }
            if (findByPaymentAndKey(refund.paymentId(), refund.idempotencyKey()).isPresent()) {
                return false;
            }
            refundMap.put(refund.id(), refund);
            return true;
        }

        @Override
        public boolean resolveFromPending(Refund updated) {
            if (rejectNextRefundConditionalUpdate) {
                rejectNextRefundConditionalUpdate = false;
                if (concurrentFinalRefund != null) {
                    refundMap.put(concurrentFinalRefund.id(), concurrentFinalRefund);
                }
                return false;
            }
            Refund cur = refundMap.get(updated.id());
            if (cur == null || cur.status() != RefundStatus.PENDING) {
                return false;
            }
            refundMap.put(updated.id(), updated);
            return true;
        }
    };

    public final OutboxEventRepository outbox = new OutboxEventRepository() {
        @Override
        public void insert(OutboxEvent event) {
            outboxList.add(new OutboxEvent(event.id(), seqGen.getAndIncrement(), event.aggregateType(),
                    event.aggregateId(), event.eventType(), event.payload(), event.createdAt(), event.publishedAt()));
        }

        @Override
        public List<OutboxEvent> findUnpublished(int limit) {
            return outboxList.stream().filter(e -> e.publishedAt() == null).limit(limit).toList();
        }

        @Override
        public boolean markPublished(String id, Instant publishedAt) {
            for (int i = 0; i < outboxList.size(); i++) {
                OutboxEvent cur = outboxList.get(i);
                if (cur.id().equals(id) && cur.publishedAt() == null) {
                    outboxList.set(i, new OutboxEvent(cur.id(), cur.seq(), cur.aggregateType(),
                            cur.aggregateId(), cur.eventType(), cur.payload(), cur.createdAt(), publishedAt));
                    return true;
                }
            }
            return false;
        }
    };

    public final GatewayEventRepository gatewayEvents = event -> gatewayEventMap.putIfAbsent(event.eventId(), event) == null;
}
