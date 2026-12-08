package com.ecommerce.api.service.impl;

import com.ecommerce.api.service.OrderService;
import com.ecommerce.api.service.PaymentGatewayService;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentGatewayServiceImpl implements PaymentGatewayService {

    private final OrderService orderService;

    @Override
    @TimeLimiter(name = "paymentService")
    @Retry(name = "paymentService")
    @CircuitBreaker(name = "paymentService", fallbackMethod = "processPaymentFallback")
    public CompletableFuture<String> processPayment(
            Long orderId,
            BigDecimal amount,
            boolean simulateSlow,
            boolean simulateFailure
    ) {
        return CompletableFuture.supplyAsync(() -> {
            log.info("Ödeme sağlayıcıya istek gönderiliyor. orderId={}, amount={}", orderId, amount);

            if (simulateSlow) {
                try {
                    // application.yaml içindeki 3s TimeLimiter eşiğini aşmak için 4.5s bekleme
                    Thread.sleep(4500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Ödeme isteği kesintiye uğradı", e);
                }
            }

            if (simulateFailure) {
                throw new RuntimeException("Ödeme sağlayıcı servisi geçici olarak yanıt vermiyor (503 Service Unavailable)");
            }

            String transactionId = "TXN-" + UUID.randomUUID();
            log.info("Ödeme sağlayıcı onayı alındı. orderId={}, transactionId={}", orderId, transactionId);
            return transactionId;
        });
    }

    public CompletableFuture<String> processPaymentFallback(
            Long orderId,
            BigDecimal amount,
            boolean simulateSlow,
            boolean simulateFailure,
            Throwable throwable
    ) {
        log.error("[RESILIENCE4J FALLBACK] Ödeme işlemi başarısız veya zaman aşımına uğradı. Sipariş iptal edilip stoklar geri yükleniyor. orderId={}, sebep={}",
                orderId, throwable.getMessage());

        orderService.cancelOrderAndRestoreStock(
                orderId,
                "Ödeme servisi erişilemez durumda (Fallback): " + throwable.getMessage()
        );

        return CompletableFuture.completedFuture("FALLBACK_CANCELLED");
    }
}