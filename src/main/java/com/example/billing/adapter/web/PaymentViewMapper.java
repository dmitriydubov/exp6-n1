package com.example.billing.adapter.web;

import com.example.billing.application.PaymentWriteResult;
import com.example.billing.application.ReconcileResult;
import com.example.billing.application.RefundWriteResult;
import com.example.billing.application.WebhookResult;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.util.List;
import java.util.function.BiFunction;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Maps payment, refund, reconcile, and webhook domain results to HTTP views and status responses.
 */
public final class PaymentViewMapper {

    private PaymentViewMapper() {
    }

    public static ResponseEntity<PaymentView> toPaymentWriteResponse(PaymentWriteResult res) {
        return toWriteResponse(res.payment(), res.replayed(),
                res.payment().status() == PaymentStatus.PENDING, PaymentViewMapper::toPaymentView);
    }

    public static ResponseEntity<RefundView> toRefundWriteResponse(RefundWriteResult res) {
        return toWriteResponse(res.refund(), res.replayed(),
                res.refund().status() == RefundStatus.PENDING, PaymentViewMapper::toRefundView);
    }

    public static List<PaymentView> toPaymentViews(List<Payment> items) {
        return items.stream().map(p -> toPaymentView(p, false)).toList();
    }

    public static List<RefundView> toRefundViews(List<Refund> items) {
        return items.stream().map(r -> toRefundView(r, false)).toList();
    }

    private static <T, V> ResponseEntity<V> toWriteResponse(
            T item, boolean replayed, boolean pending, BiFunction<T, Boolean, V> mapper) {
        HttpStatus status = resolveWriteStatus(replayed, pending);
        return ResponseEntity.status(status).body(mapper.apply(item, replayed));
    }

    public static HttpStatus resolveWriteStatus(boolean replayed, boolean pending) {
        if (replayed) {
            return HttpStatus.OK;
        }
        return pending ? HttpStatus.ACCEPTED : HttpStatus.CREATED;
    }

    public static PaymentView toPaymentView(Payment p, boolean replayed) {
        String amt = p.amount().toString();
        String refAmt = p.refundedAmount().toString();
        String created = p.createdAt().toString();
        String updated = p.updatedAt().toString();
        return new PaymentView(p.id(), p.invoiceId(), p.accountId(), amt, refAmt,
                p.status().name(), p.chargeId(), p.failureReason(), p.attempts(), created, updated, replayed);
    }

    public static RefundView toRefundView(Refund r, boolean replayed) {
        return new RefundView(r.id(), r.paymentId(), r.amount().toString(), r.status().name(),
                r.gatewayRefundId(), r.failureReason(), r.createdAt().toString(), r.updatedAt().toString(), replayed);
    }

    public static ReconcileView toReconcileView(ReconcileResult res) {
        return new ReconcileView(res.checked(), res.succeeded(), res.failed(), res.stillPending());
    }

    public static WebhookOutcomeView toWebhookOutcomeView(WebhookResult res) {
        return new WebhookOutcomeView(res.eventId(), res.outcome().name());
    }
}
