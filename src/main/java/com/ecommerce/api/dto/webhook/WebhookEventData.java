package com.ecommerce.api.dto.webhook;

import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;

@Getter
@Builder
public class WebhookEventData {
    private String provider;       // "STRIPE" veya "IYZICO"
    private String eventId;        // Idempotency için benzersiz olay ID'si
    private Long orderId;          // Sistemdeki sipariş ID'si
    private BigDecimal amount;     // Ödeme tutarı
    private boolean success;       // Ödeme başarılı mı?
    private String failureReason;  // Başarısızsa nedeni
}