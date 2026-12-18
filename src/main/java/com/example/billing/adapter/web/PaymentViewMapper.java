package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentViews.PaymentView;
import com.example.billing.adapter.web.PaymentViews.ReconciliationView;
import com.example.billing.adapter.web.PaymentViews.RefundView;
import com.example.billing.adapter.web.PaymentViews.WebhookAckView;
import com.example.billing.application.PaymentWriteResult;
import com.example.billing.application.ReconciliationResult;
import com.example.billing.application.RefundWriteResult;
import com.example.billing.application.WebhookResult;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Maps payment, refund, webhook, and reconciliation domain records to HTTP views and responses.
 */
public final class PaymentViewMapper {

    private PaymentViewMapper() {
    }

    public static ResponseEntity<PaymentView> toPaymentResponse(PaymentWriteResult result) {
        HttpStatus status = writeStatus(result.replayed(), result.payment().status() == PaymentStatus.PENDING);
        return ResponseEntity.status(status).body(toPaymentView(result.payment(), result.replayed()));
    }

    public static ResponseEntity<RefundView> toRefundResponse(RefundWriteResult result) {
        HttpStatus status = writeStatus(result.replayed(), result.refund().status() == RefundStatus.PENDING);
        return ResponseEntity.status(status).body(toRefundView(result.refund(), result.replayed()));
    }

    public static List<PaymentView> toPaymentViews(List<Payment> list) {
        return list.stream().map(p -> toPaymentView(p, false)).toList();
    }

    public static List<RefundView> toRefundViews(List<Refund> list) {
        return list.stream().map(r -> toRefundView(r, false)).toList();
    }

    public static PaymentView toPaymentView(Payment p, boolean replayed) {
        String amountText = p.amount().toString();
        String refundedText = p.refundedAmount().toString();
        return new PaymentView(p.id(), p.invoiceId(), p.accountId(), amountText, refundedText,
                p.status().name(), p.chargeId(), p.failureReason(), p.attempts(),
                p.createdAt().toString(), p.updatedAt().toString(), replayed);
    }

    public static RefundView toRefundView(Refund r, boolean replayed) {
        String amountText = r.amount().toString();
        return new RefundView(r.id(), r.paymentId(), amountText, r.status().name(),
                r.gatewayRefundId(), r.failureReason(), r.createdAt().toString(), r.updatedAt().toString(), replayed);
    }

    public static WebhookAckView toWebhookAckView(WebhookResult result) {
        return new WebhookAckView(result.eventId(), result.outcome().name());
    }

    public static ReconciliationView toReconciliationView(ReconciliationResult result) {
        return new ReconciliationView(
                result.checked(), result.succeeded(), result.failed(), result.stillPending());
    }

    private static HttpStatus writeStatus(boolean replayed, boolean pending) {
        if (replayed) {
            return HttpStatus.OK;
        }
        return pending ? HttpStatus.ACCEPTED : HttpStatus.CREATED;
    }
}
