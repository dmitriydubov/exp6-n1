package com.example.billing.adapter.web;

import com.example.billing.application.PaymentService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for initiating and reading invoice payments.
 */
@RestController
public class PaymentController {

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PostMapping("/api/invoices/{invoiceId}/payments")
    public ResponseEntity<PaymentView> create(
            @PathVariable("invoiceId") String invoiceId,
            @RequestBody CreatePaymentRequest req
    ) {
        return PaymentViewMapper.toPaymentWriteResponse(payments.createPayment(invoiceId, req.idempotencyKey()));
    }

    @GetMapping("/api/invoices/{invoiceId}/payments")
    public List<PaymentView> listByInvoice(@PathVariable("invoiceId") String invoiceId) {
        return PaymentViewMapper.toPaymentViews(payments.listByInvoice(invoiceId));
    }

    @GetMapping("/api/payments/{paymentId}")
    public PaymentView getById(@PathVariable("paymentId") String paymentId) {
        return PaymentViewMapper.toPaymentView(payments.getById(paymentId), false);
    }
}
