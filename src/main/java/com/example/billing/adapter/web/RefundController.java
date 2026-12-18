package com.example.billing.adapter.web;

import com.example.billing.application.RefundService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for creating and listing partial or full payment refunds.
 */
@RestController
public class RefundController {

    private final RefundService refunds;

    public RefundController(RefundService refunds) {
        this.refunds = refunds;
    }

    @PostMapping("/api/payments/{paymentId}/refunds")
    public ResponseEntity<RefundView> create(
            @PathVariable("paymentId") String paymentId,
            @RequestBody CreateRefundRequest req
    ) {
        return PaymentViewMapper.toRefundWriteResponse(
                refunds.createRefund(paymentId, req.idempotencyKey(), req.amount()));
    }

    @GetMapping("/api/payments/{paymentId}/refunds")
    public List<RefundView> list(@PathVariable("paymentId") String paymentId) {
        return PaymentViewMapper.toRefundViews(refunds.listByPayment(paymentId));
    }
}
