package com.ecommerce.api.dto.webhook;

import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;

@Getter
@Builder
public class WebhookEventData {
    private String provider;       // "STRIPE" veya "IYZICO"
    private String eventId;        // Idempotency icin benzersiz olay ID'si
    private String eventType;      // Ornegin: payment_intent.succeeded
    private Long orderId;          // Sistemdeki siparis ID'si
    private BigDecimal amount;     // Odeme tutari
    private boolean success;       // Odeme basarili mi?
    private boolean ignored;       // Desteklenmeyen/yoksayilan olay tipi mi?
    private String failureReason;  // Basarisizsa nedeni
}