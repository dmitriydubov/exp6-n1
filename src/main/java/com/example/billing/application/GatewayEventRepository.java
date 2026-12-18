package com.example.billing.application;

import com.example.billing.domain.GatewayWebhookEvent;

public interface GatewayEventRepository {

    boolean insertIfAbsent(GatewayWebhookEvent event);
}
