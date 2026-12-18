package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.OutboxEvent;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * In-memory application test harness for payment, refund, webhook, reconcile, and outbox services.
 */
public final class PaymentTestFixture {

    public final BillingTestFixture base = new BillingTestFixture();
    public final InMemoryPaymentPorts ports = base.paymentPorts;

    public final List<GatewayChargeCommand> chargeCalls = new ArrayList<>();
    public final List<String> chargeStatusCalls = new ArrayList<>();
    public final List<GatewayRefundCommand> refundCalls = new ArrayList<>();
    public final List<String> refundStatusCalls = new ArrayList<>();
    public final List<Duration> recordedSleeps = new ArrayList<>();
    public final List<OutboxEvent> publishedEvents = new ArrayList<>();

    private final Deque<GatewayChargeOutcome> chargeQueue = new ArrayDeque<>();
    private final Deque<GatewayStatusOutcome> chargeStatusQueue = new ArrayDeque<>();
    private final Deque<GatewayRefundOutcome> refundQueue = new ArrayDeque<>();
    private final Deque<GatewayRefundStatusOutcome> refundStatusQueue = new ArrayDeque<>();
    private int failPublishAtCall = -1;
    private int publishCallsMade;

    public final PaymentGatewayPort gateway = new PaymentGatewayPort() {
        @Override
        public GatewayChargeOutcome charge(GatewayChargeCommand command) {
            chargeCalls.add(command);
            return chargeQueue.isEmpty() ? GatewayChargeOutcome.succeeded("ch_1") : chargeQueue.removeFirst();
        }

        @Override
        public GatewayStatusOutcome getChargeStatus(String merchantReference) {
            chargeStatusCalls.add(merchantReference);
            return chargeStatusQueue.isEmpty()
                    ? GatewayStatusOutcome.succeeded("ch_1")
                    : chargeStatusQueue.removeFirst();
        }

        @Override
        public GatewayRefundOutcome refund(GatewayRefundCommand command) {
            refundCalls.add(command);
            return refundQueue.isEmpty() ? GatewayRefundOutcome.succeeded("re_1") : refundQueue.removeFirst();
        }

        @Override
        public GatewayRefundStatusOutcome getRefundStatus(String merchantReference) {
            refundStatusCalls.add(merchantReference);
            return refundStatusQueue.isEmpty()
                    ? GatewayRefundStatusOutcome.succeeded("re_1")
                    : refundStatusQueue.removeFirst();
        }
    };

    public final BackoffSleeper sleeper = d -> recordedSleeps.add(d);

    public final OutboxPublisherPort publisher = event -> {
        publishCallsMade++;
        if (publishCallsMade == failPublishAtCall) {
            throw new IllegalStateException("simulated publish failure");
        }
        publishedEvents.add(event);
    };

    public final GatewayRetryRunner retryRunner = new GatewayRetryRunner(
            new GatewayRetryPolicy(3, Duration.ofMillis(200)), sleeper);
    public final PaymentTxWriter paymentTxWriter = new PaymentTxWriter(
            base.invoices, ports.payments, ports.outbox, base.auditService, base.ids, base.clock);
    public final PaymentService paymentService = new PaymentService(
            paymentTxWriter, gateway, retryRunner, base.invoices, ports.payments);
    public final RefundTxWriter refundTxWriter = new RefundTxWriter(
            ports.payments, ports.refunds, ports.outbox, base.auditService, base.ids, base.clock);
    public final RefundService refundService = new RefundService(
            refundTxWriter, gateway, retryRunner, ports.payments, ports.refunds);
    public final WebhookTxWriter webhookTxWriter = new WebhookTxWriter(
            ports.gatewayEvents, base.invoices, ports.payments, paymentTxWriter, base.clock);
    public final ReconcileService reconcileService = new ReconcileService(
            gateway, paymentTxWriter, refundTxWriter, Duration.ofMinutes(15), base.clock);
    public final OutboxTxWriter outboxTxWriter = new OutboxTxWriter(ports.outbox, base.clock);
    public final OutboxService outboxService = new OutboxService(ports.outbox, publisher, outboxTxWriter);

    public Invoice seedStandardInvoice() {
        base.planService.create(new CreatePlanCommand(
                "PAY_M", "Pay Monthly", "GROWTH", "MONTHLY", "60.25", 100L, "0.10"));
        return seedStandardInvoiceForNewOrg("org-a");
    }

    public Invoice seedStandardInvoiceForNewOrg(String externalRef) {
        Account account = base.accountService.create(new CreateAccountCommand(externalRef, "Org " + externalRef));
        return base.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PAY_M", 2, "2027-03-01")).initialInvoice();
    }

    public void enqueueCharge(GatewayChargeOutcome... outcomes) {
        chargeQueue.addAll(List.of(outcomes));
    }

    public void enqueueChargeStatus(GatewayStatusOutcome... outcomes) {
        chargeStatusQueue.addAll(List.of(outcomes));
    }

    public void enqueueRefund(GatewayRefundOutcome... outcomes) {
        refundQueue.addAll(List.of(outcomes));
    }

    public void enqueueRefundStatus(GatewayRefundStatusOutcome... outcomes) {
        refundStatusQueue.addAll(List.of(outcomes));
    }

    public void failPublishOnCall(int callNumber) {
        this.failPublishAtCall = callNumber;
        this.publishCallsMade = 0;
    }
}
