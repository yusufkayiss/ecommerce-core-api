package com.ecommerce.api.service.webhook;

import com.ecommerce.api.dto.webhook.WebhookEventData;

public interface PaymentWebhookStrategy {

    String getProviderName();

    WebhookEventData verifyAndParse(String rawPayload, String signatureHeader);
}