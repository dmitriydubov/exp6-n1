package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentViews.PaymentRequest;
import com.example.billing.adapter.web.PaymentViews.PaymentView;
import com.example.billing.application.CreatePaymentCommand;
import com.example.billing.application.PaymentService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for initiating and reading invoice payments.
 */
@RestController
@RequestMapping("/api")
public class PaymentController {

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PostMapping("/invoices/{invoiceId}/payments")
    public ResponseEntity<PaymentView> create(
            @PathVariable("invoiceId") String invoiceId,
            @RequestBody PaymentRequest req
    ) {
        return PaymentViewMapper.toPaymentResponse(
                payments.createPayment(new CreatePaymentCommand(invoiceId, req.idempotencyKey())));
    }

    @GetMapping("/payments/{paymentId}")
    public PaymentView get(@PathVariable("paymentId") String paymentId) {
        return PaymentViewMapper.toPaymentView(payments.getById(paymentId), false);
    }

    @GetMapping("/invoices/{invoiceId}/payments")
    public List<PaymentView> listByInvoice(@PathVariable("invoiceId") String invoiceId) {
        return PaymentViewMapper.toPaymentViews(payments.listByInvoice(invoiceId));
    }
}
