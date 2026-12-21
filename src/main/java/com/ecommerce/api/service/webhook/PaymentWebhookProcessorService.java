package com.ecommerce.api.service.webhook;

import com.ecommerce.api.config.RabbitMQConfig;
import com.ecommerce.api.dto.event.PaymentCompletedEvent;
import com.ecommerce.api.dto.event.PaymentFailedEvent;
import com.ecommerce.api.dto.webhook.WebhookEventData;
import com.ecommerce.api.dto.webhook.WebhookProcessingResult;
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
    private static final String STATE_PROCESSING = "PROCESSING";
    private static final String STATE_PROCESSED = "PROCESSED";
    private static final Duration PROCESSING_LOCK_TTL = Duration.ofMinutes(2);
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

    public WebhookProcessingResult processWebhook(String provider, String rawPayload, String signatureHeader) {
        PaymentWebhookStrategy strategy = strategies.get(provider.toUpperCase());
        if (strategy == null) {
            throw new IllegalArgumentException("Unsupported payment provider: " + provider);
        }

        // 1. Kriptografik imza dogrulama ve ayristirma
        WebhookEventData eventData = strategy.verifyAndParse(rawPayload, signatureHeader);

        if (eventData.isIgnored()) {
            log.info("[WEBHOOK IGNORED] Islem disi olay tipi yoksayildi. provider={}, eventId={}, type={}",
                    eventData.getProvider(), eventData.getEventId(), eventData.getEventType());
            return WebhookProcessingResult.IGNORED;
        }

        // 2. Kisa sureli PROCESSING kilidi al (es zamanli ayni istegi engeller, publish oncesi PROCESSED yazmaz)
        String redisKey = IDEMPOTENCY_PREFIX + eventData.getProvider() + ":" + eventData.getEventId();
        Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(redisKey, STATE_PROCESSING, PROCESSING_LOCK_TTL);

        if (Boolean.FALSE.equals(acquired)) {
            log.info("[WEBHOOK IDEMPOTENCY] Mukerrer veya islenmekte olan webhook engellendi. provider={}, eventId={}, orderId={}",
                    eventData.getProvider(), eventData.getEventId(), eventData.getOrderId());
            return WebhookProcessingResult.DUPLICATE_IGNORED;
        }

        // 3. RabbitMQ Saga akisina olay yayinla; basarisizsa kilidi serbest birak
        try {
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
                log.info("[WEBHOOK -> SAGA] Odeme onaylandi ve kuyruga iletildi. provider={}, orderId={}, eventId={}",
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
                log.warn("[WEBHOOK -> SAGA] Odeme basarisiz ve telafi akisi tetiklendi. provider={}, orderId={}, sebep={}",
                        eventData.getProvider(), eventData.getOrderId(), eventData.getFailureReason());
            }
        } catch (RuntimeException e) {
            redisTemplate.delete(redisKey);
            throw e;
        }

        // 4. Publish basarili olduktan SONRA 24 saatlik PROCESSED isaretini yaz
        redisTemplate.opsForValue().set(redisKey, STATE_PROCESSED, IDEMPOTENCY_TTL);
        return WebhookProcessingResult.PROCESSED;
    }
}