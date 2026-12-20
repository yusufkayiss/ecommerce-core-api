package com.ecommerce.api.dto.event;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.LocalDateTime;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PaymentFailedEvent(
        Long orderId,
        @JsonAlias("failureReason") String reason,
        LocalDateTime failedAt
) {}