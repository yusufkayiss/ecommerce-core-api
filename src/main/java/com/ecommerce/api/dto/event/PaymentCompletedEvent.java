package com.ecommerce.api.dto.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PaymentCompletedEvent(
        Long paymentId,
        Long orderId,
        BigDecimal amount,
        LocalDateTime completedAt
) {}