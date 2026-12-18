package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentViews.RefundRequest;
import com.example.billing.adapter.web.PaymentViews.RefundView;
import com.example.billing.application.CreateRefundCommand;
import com.example.billing.application.RefundService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for creating and listing partial payment refunds.
 */
@RestController
@RequestMapping("/api/payments/{paymentId}/refunds")
public class RefundController {

    private final RefundService refunds;

    public RefundController(RefundService refunds) {
        this.refunds = refunds;
    }

    @PostMapping
    public ResponseEntity<RefundView> create(
            @PathVariable("paymentId") String paymentId,
            @RequestBody RefundRequest req
    ) {
        CreateRefundCommand cmd = new CreateRefundCommand(paymentId, req.idempotencyKey(), req.amount());
        return PaymentViewMapper.toRefundResponse(refunds.createRefund(cmd));
    }

    @GetMapping
    public List<RefundView> list(@PathVariable("paymentId") String paymentId) {
        return PaymentViewMapper.toRefundViews(refunds.listByPayment(paymentId));
    }
}
