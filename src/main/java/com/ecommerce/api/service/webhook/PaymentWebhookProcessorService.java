package com.ecommerce.api.service.webhook;

import com.ecommerce.api.config.RabbitMQConfig;
import com.ecommerce.api.dto.event.PaymentCompletedEvent;
import com.ecommerce.api.dto.event.PaymentFailedEvent;
import com.ecommerce.api.dto.webhook.WebhookEventData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class PaymentWebhookProcessorService {

    private static final String IDEMPOTENCY_PREFIX = "webhook:processed:";
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);

    private final Map<String, PaymentWebhookStrategy> strategies;
    private final StringRedisTemplate redisTemplate;
    private final RabbitTemplate rabbitTemplate;

    public PaymentWebhookProcessorService(
            List<PaymentWebhookStrategy> strategyList,
            StringRedisTemplate redisTemplate,
            RabbitTemplate rabbitTemplate
    ) {
        this.strategies = strategyList.stream()
                .collect(Collectors.toMap(
                        s -> s.getProviderName().toUpperCase(),
                        Function.identity()
                ));
        this.redisTemplate = redisTemplate;
        this.rabbitTemplate = rabbitTemplate;
    }

    public boolean processWebhook(String provider, String rawPayload, String signatureHeader) {
        PaymentWebhookStrategy strategy = strategies.get(provider.toUpperCase());
        if (strategy == null) {
            throw new IllegalArgumentException("Desteklenmeyen ödeme sağlayıcı: " + provider);
        }

        // 1. Kriptografik imza doğrulama ve ayrıştırma
        WebhookEventData eventData = strategy.verifyAndParse(rawPayload, signatureHeader);

        // 2. Redis tabanlı Webhook Idempotency koruması (SETNX)
        String redisKey = IDEMPOTENCY_PREFIX + eventData.getProvider() + ":" + eventData.getEventId();
        Boolean isFirstTime = redisTemplate.opsForValue()
                .setIfAbsent(redisKey, "PROCESSED", IDEMPOTENCY_TTL);

        if (Boolean.FALSE.equals(isFirstTime)) {
            log.info("[WEBHOOK IDEMPOTENCY] Mükerrer webhook engellendi. provider={}, eventId={}, orderId={}",
                    eventData.getProvider(), eventData.getEventId(), eventData.getOrderId());
            return false;
        }

        // 3. RabbitMQ Saga akışına olay yayınla
        if (eventData.isSuccess()) {
            Long paymentId = ThreadLocalRandom.current().nextLong(100_000L, 999_999L);
            PaymentCompletedEvent completedEvent = new PaymentCompletedEvent(
                    paymentId,
                    eventData.getOrderId(),
                    eventData.getAmount(),
                    LocalDateTime.now()
            );
            rabbitTemplate.convertAndSend(
                    RabbitMQConfig.EXCHANGE_PAYMENT,
                    RabbitMQConfig.ROUTING_KEY_PAYMENT_COMPLETED,
                    completedEvent
            );
            log.info("[WEBHOOK -> SAGA] Ödeme onaylandı ve kuyruğa iletildi. provider={}, orderId={}, eventId={}",
                    eventData.getProvider(), eventData.getOrderId(), eventData.getEventId());
        } else {
            PaymentFailedEvent failedEvent = new PaymentFailedEvent(
                    eventData.getOrderId(),
                    eventData.getFailureReason(),
                    LocalDateTime.now()
            );
            rabbitTemplate.convertAndSend(
                    RabbitMQConfig.EXCHANGE_PAYMENT,
                    RabbitMQConfig.ROUTING_KEY_PAYMENT_FAILED,
                    failedEvent
            );
            log.warn("[WEBHOOK -> SAGA] Ödeme başarısız ve telafi akışı tetiklendi. provider={}, orderId={}, sebep={}",
                    eventData.getProvider(), eventData.getOrderId(), eventData.getFailureReason());
        }

        return true;
    }
}