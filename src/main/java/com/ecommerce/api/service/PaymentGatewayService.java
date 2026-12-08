package com.ecommerce.api.service;

import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;

public interface PaymentGatewayService {

    CompletableFuture<String> processPayment(Long orderId, BigDecimal amount, boolean simulateSlow, boolean simulateFailure);
}