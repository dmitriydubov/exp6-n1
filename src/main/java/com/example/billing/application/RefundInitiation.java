package com.example.billing.application;

import com.example.billing.domain.Refund;

public record RefundInitiation(Refund refund, String chargeId, boolean replayed) {
}
