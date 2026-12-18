package com.example.billing.application;

import com.example.billing.adapter.outbox.JacksonOutboxPayloadSerializer;
import com.example.billing.adapter.web.JacksonWebhookPayloadParser;
import com.example.billing.domain.Account;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Money;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.PaymentGatewayEvent;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

/**
 * In-memory test harness for payments, refunds, webhooks, outbox, and reconciliation unit tests.
 */
public final class PaymentTestFixture {

    public static final String SECRET = "local-dev-secret";

    public final BillingTestFixture base = new BillingTestFixture();
    public final InMemoryRefundRepository refunds = new InMemoryRefundRepository();
    public final InMemoryOutboxRepository outbox = new InMemoryOutboxRepository();
    public final InMemoryGatewayEventRepository gatewayEvents = new InMemoryGatewayEventRepository();
    public final StubGatewayClient gateway = new StubGatewayClient();
    public final List<Duration> recordedSleeps = new ArrayList<>();
    public final List<OutboxEvent> publishedEvents = new ArrayList<>();
    public final JsonMapper json = JsonMapper.builder().build();

    public final OutboxPayloadSerializer serializer = new JacksonOutboxPayloadSerializer(json);
    public final SettlementJournal journal = new SettlementJournal(outbox, serializer, base.auditService, base.ids);
    public final PaymentSettlementSteps paymentSteps =
            new PaymentSettlementSteps(base.invoices, base.payments, journal, base.clock);
    public final RefundSettlementSteps refundSteps =
            new RefundSettlementSteps(base.payments, refunds, journal, base.clock);
    public final GatewayRetryExecutor retries = new GatewayRetryExecutor(3, Duration.ofMillis(200), d -> {
        recordedSleeps.add(d);
        return true;
    });
    public final GatewayOperationRunner runner = new GatewayOperationRunner(gateway, retries);
    public final PaymentService paymentService =
            new PaymentService(paymentSteps, base.payments, base.invoiceService, runner);
    public final RefundService refundService =
            new RefundService(refundSteps, paymentService, refunds, runner);
    public final WebhookSignatureVerifier signatureVerifier =
            new WebhookSignatureVerifier(SECRET, Duration.ofMinutes(5), base.clock);
    public final WebhookTransactionSteps webhookTxSteps =
            new WebhookTransactionSteps(gatewayEvents, base.payments, base.invoices, paymentSteps, base.clock);
    public final PaymentWebhookService webhookService = new PaymentWebhookService(
            signatureVerifier, new JacksonWebhookPayloadParser(json), webhookTxSteps);
    public final ReconciliationService reconciliationService = new ReconciliationService(
            new ReconciliationTargets(base.payments, refunds, paymentSteps, refundSteps),
            runner, Duration.ofMinutes(15), base.clock);
    public final OutboxTransactionSteps outboxTxSteps = new OutboxTransactionSteps(outbox, base.clock);

    public Invoice createSampleInvoice() {
        base.planService.create(new CreatePlanCommand("PAY_M", "Pay M", "GROWTH", "MONTHLY", "60.25", 100L, "0.10"));
        Account acc = base.accountService.create(new CreateAccountCommand("org-a", "Org A"));
        return base.subscriptionService.create(
                new CreateSubscriptionCommand(acc.id(), "PAY_M", 2, "2027-03-01")).initialInvoice();
    }

    public String signWebhook(byte[] body) {
        return signWebhook(base.clock.instant().getEpochSecond(), body);
    }

    public String signWebhook(long epochSecond, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(Long.toString(epochSecond).getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            return "t=" + epochSecond + ",v1=" + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static final class StubGatewayClient implements PaymentGatewayClient {
        private final Deque<GatewayChargeOutcome> chargeQueue = new ArrayDeque<>();
        private final Deque<GatewayChargeOutcome> chargeStatusQueue = new ArrayDeque<>();
        private final Deque<GatewayRefundOutcome> refundQueue = new ArrayDeque<>();
        private final Deque<GatewayRefundOutcome> refundStatusQueue = new ArrayDeque<>();
        public final List<GatewayChargeCommand> chargeCalls = new ArrayList<>();
        public final List<GatewayRefundCommand> refundCalls = new ArrayList<>();
        public final List<String> chargeStatusCalls = new ArrayList<>();
        public final List<String> refundStatusCalls = new ArrayList<>();

        public void enqueueCharge(GatewayChargeOutcome... outcomes) {
            for (GatewayChargeOutcome o : outcomes) {
                chargeQueue.addLast(o);
            }
        }

        public void enqueueChargeStatus(GatewayChargeOutcome... outcomes) {
            for (GatewayChargeOutcome o : outcomes) {
                chargeStatusQueue.addLast(o);
            }
        }

        public void enqueueRefund(GatewayRefundOutcome... outcomes) {
            for (GatewayRefundOutcome o : outcomes) {
                refundQueue.addLast(o);
            }
        }

        public void enqueueRefundStatus(GatewayRefundOutcome... outcomes) {
            for (GatewayRefundOutcome o : outcomes) {
                refundStatusQueue.addLast(o);
            }
        }

        @Override
        public GatewayChargeOutcome createCharge(GatewayChargeCommand command) {
            chargeCalls.add(command);
            return chargeQueue.isEmpty() ? GatewayChargeOutcome.succeeded("ch_1") : chargeQueue.removeFirst();
        }

        @Override
        public GatewayChargeOutcome fetchChargeStatus(String paymentId) {
            chargeStatusCalls.add(paymentId);
            return chargeStatusQueue.isEmpty() ? GatewayChargeOutcome.succeeded("ch_7") : chargeStatusQueue.removeFirst();
        }

        @Override
        public GatewayRefundOutcome createRefund(GatewayRefundCommand command) {
            refundCalls.add(command);
            return refundQueue.isEmpty() ? GatewayRefundOutcome.succeeded("re_1") : refundQueue.removeFirst();
        }

        @Override
        public GatewayRefundOutcome fetchRefundStatus(String refundId) {
            refundStatusCalls.add(refundId);
            return refundStatusQueue.isEmpty() ? GatewayRefundOutcome.succeeded("re_7") : refundStatusQueue.removeFirst();
        }
    }

    public static final class InMemoryRefundRepository implements RefundRepository {
        private final Map<String, Refund> rows = new LinkedHashMap<>();
        private boolean forceInsertRace;
        private Refund racedRefund;
        private boolean forceAlreadyClosed;

        @Override
        public Optional<Refund> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<Refund> findByIdempotencyKey(String paymentId, String idempotencyKey) {
            return rows.values().stream()
                    .filter(r -> r.paymentId().equals(paymentId) && r.idempotencyKey().equals(idempotencyKey))
                    .findFirst();
        }

        @Override
        public List<Refund> findByPaymentId(String paymentId) {
            return rows.values().stream().filter(r -> r.paymentId().equals(paymentId)).toList();
        }

        @Override
        public Money sumPendingAmountByPaymentId(String paymentId) {
            Money total = Money.ZERO;
            for (Refund r : rows.values()) {
                if (r.paymentId().equals(paymentId) && r.status() == RefundStatus.PENDING) {
                    total = total.add(r.amount());
                }
            }
            return total;
        }

        @Override
        public List<Refund> findStuckPending(Instant cutoff, int limit) {
            return rows.values().stream()
                    .filter(r -> r.status() == RefundStatus.PENDING && !r.createdAt().isAfter(cutoff))
                    .limit(limit).toList();
        }

        @Override
        public boolean insertIfAbsent(Refund refund) {
            if (forceInsertRace) {
                if (racedRefund != null) {
                    rows.put(racedRefund.id(), racedRefund);
                }
                return false;
            }
            if (findByIdempotencyKey(refund.paymentId(), refund.idempotencyKey()).isPresent()) {
                return false;
            }
            rows.put(refund.id(), refund);
            return true;
        }

        @Override
        public boolean transitionFromPending(Refund refund) {
            Refund cur = rows.get(refund.id());
            if (forceAlreadyClosed || cur == null || cur.status() != RefundStatus.PENDING) {
                return false;
            }
            rows.put(refund.id(), refund);
            return true;
        }

        public void simulateInsertRace(Refund winner) {
            this.forceInsertRace = true;
            this.racedRefund = winner;
        }

        public void clearInsertRace() {
            this.forceInsertRace = false;
            this.racedRefund = null;
        }

        public void setForceAlreadyClosed(boolean value) {
            this.forceAlreadyClosed = value;
        }
    }

    public static final class InMemoryOutboxRepository implements OutboxEventRepository {
        private final AtomicLong seqGen = new AtomicLong(1);
        private final Map<String, OutboxEvent> rows = new LinkedHashMap<>();

        @Override
        public void insert(OutboxEvent event) {
            long seq = seqGen.getAndIncrement();
            rows.put(event.id(), new OutboxEvent(event.id(), seq, event.aggregateType(), event.aggregateId(),
                    event.eventType(), event.payload(), event.createdAt(), event.publishedAt()));
        }

        @Override
        public List<OutboxEvent> findUnpublished(int limit) {
            return rows.values().stream().filter(e -> e.publishedAt() == null).limit(limit).toList();
        }

        @Override
        public boolean markPublished(String id, Instant publishedAt) {
            OutboxEvent cur = rows.get(id);
            if (cur == null || cur.publishedAt() != null) {
                return false;
            }
            rows.put(id, new OutboxEvent(cur.id(), cur.seq(), cur.aggregateType(), cur.aggregateId(),
                    cur.eventType(), cur.payload(), cur.createdAt(), publishedAt));
            return true;
        }

        public List<OutboxEvent> all() {
            return List.copyOf(rows.values());
        }
    }

    public static final class InMemoryGatewayEventRepository implements PaymentGatewayEventRepository {
        private final Map<String, PaymentGatewayEvent> rows = new LinkedHashMap<>();

        @Override
        public boolean insertIfAbsent(PaymentGatewayEvent event) {
            return rows.putIfAbsent(event.eventId(), event) == null;
        }
    }
}
