package com.ecommerce.api.service.webhook;

import com.ecommerce.api.config.RabbitMQConfig;
import com.ecommerce.api.dto.event.PaymentCompletedEvent;
import com.ecommerce.api.dto.event.PaymentFailedEvent;
import com.ecommerce.api.dto.webhook.WebhookProcessingResult;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentWebhookProcessorServiceTest {

    private static final String STRIPE_SECRET = "whsec_test_secret_123";

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private RabbitTemplate rabbitTemplate;

    private PaymentWebhookProcessorService processorService;

    @BeforeEach
    void setUp() {
        StripeWebhookStrategy stripeStrategy = new StripeWebhookStrategy(JsonMapper.builder().build());
        ReflectionTestUtils.setField(stripeStrategy, "webhookSecret", STRIPE_SECRET);
        ReflectionTestUtils.setField(stripeStrategy, "toleranceSeconds", 300L);

        processorService = new PaymentWebhookProcessorService(
                List.of(stripeStrategy),
                redisTemplate,
                rabbitTemplate
        );
    }

    @Test
    @DisplayName("Desteklenmeyen Stripe event tipi (payment_intent.created) IGNORED donmeli, RabbitMQ ve Redis'e yazilmamali")
    void shouldIgnoreUnsupportedStripeEventTypes() {
        String payload = stripePayload("evt_created_1", "payment_intent.created", 42L, 150000L);
        String signature = signStripe(payload);

        WebhookProcessingResult result = processorService.processWebhook("STRIPE", payload, signature);

        assertThat(result).isEqualTo(WebhookProcessingResult.IGNORED);
        verifyNoInteractions(rabbitTemplate);
        verifyNoInteractions(redisTemplate);
    }

    @Test
    @DisplayName("Ayni eventId tekrar gelirse DUPLICATE_IGNORED donmeli ve RabbitMQ'ya yazilmamali")
    void shouldReturnDuplicateIgnoredWhenAlreadyProcessed() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        String payload = stripePayload("evt_dup_1", "payment_intent.succeeded", 42L, 150000L);
        String signature = signStripe(payload);

        WebhookProcessingResult result = processorService.processWebhook("STRIPE", payload, signature);

        assertThat(result).isEqualTo(WebhookProcessingResult.DUPLICATE_IGNORED);
        verifyNoInteractions(rabbitTemplate);
    }

    @Test
    @DisplayName("payment_intent.payment_failed eventi PaymentFailedEvent yayinlamali ve sonrasinda PROCESSED yazmali")
    void shouldProcessPaymentIntentFailedEvent() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        String payload = stripePayload("evt_failed_1", "payment_intent.payment_failed", 42L, 150000L);
        String signature = signStripe(payload);

        WebhookProcessingResult result = processorService.processWebhook("STRIPE", payload, signature);

        assertThat(result).isEqualTo(WebhookProcessingResult.PROCESSED);
        InOrder inOrder = inOrder(rabbitTemplate, valueOperations);
        inOrder.verify(rabbitTemplate).convertAndSend(
                eq(RabbitMQConfig.EXCHANGE_PAYMENT),
                eq(RabbitMQConfig.ROUTING_KEY_PAYMENT_FAILED),
                any(PaymentFailedEvent.class)
        );
        inOrder.verify(valueOperations).set(
                eq("webhook:processed:STRIPE:evt_failed_1"),
                eq("PROCESSED"),
                eq(Duration.ofHours(24))
        );
    }

    @Test
    @DisplayName("payment_intent.succeeded icin PROCESSED isareti RabbitMQ publish isleminden SONRA yazilmali")
    void shouldMarkProcessedOnlyAfterSuccessfulPublish() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        String payload = stripePayload("evt_ok_1", "payment_intent.succeeded", 42L, 150000L);
        String signature = signStripe(payload);

        WebhookProcessingResult result = processorService.processWebhook("STRIPE", payload, signature);

        assertThat(result).isEqualTo(WebhookProcessingResult.PROCESSED);
        verify(valueOperations, never()).setIfAbsent(anyString(), eq("PROCESSED"), any(Duration.class));

        InOrder inOrder = inOrder(rabbitTemplate, valueOperations);
        inOrder.verify(rabbitTemplate).convertAndSend(
                eq(RabbitMQConfig.EXCHANGE_PAYMENT),
                eq(RabbitMQConfig.ROUTING_KEY_PAYMENT_COMPLETED),
                any(PaymentCompletedEvent.class)
        );
        inOrder.verify(valueOperations).set(
                eq("webhook:processed:STRIPE:evt_ok_1"),
                eq("PROCESSED"),
                eq(Duration.ofHours(24))
        );
    }

    @Test
    @DisplayName("RabbitMQ publish hata verirse PROCESSED yazilmamali ve gecici kilit temizlenmeli")
    void shouldReleaseLockAndNotMarkProcessedWhenPublishFails() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        doThrow(new AmqpException("RabbitMQ down"))
                .when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class));

        String payload = stripePayload("evt_err_1", "payment_intent.succeeded", 42L, 150000L);
        String signature = signStripe(payload);

        assertThatThrownBy(() -> processorService.processWebhook("STRIPE", payload, signature))
                .isInstanceOf(AmqpException.class);

        verify(valueOperations, never()).setIfAbsent(anyString(), eq("PROCESSED"), any(Duration.class));
        verify(valueOperations, never()).set(anyString(), eq("PROCESSED"), any(Duration.class));
        verify(redisTemplate).delete("webhook:processed:STRIPE:evt_err_1");
    }

    private String stripePayload(String eventId, String eventType, long orderId, long amountCents) {
        return """
                {
                  "id": "%s",
                  "type": "%s",
                  "data": {
                    "object": {
                      "amount": %d,
                      "metadata": {
                        "orderId": "%d"
                      },
                      "last_payment_error": {
                        "message": "Card declined"
                      }
                    }
                  }
                }
                """.formatted(eventId, eventType, amountCents, orderId);
    }

    private String signStripe(String payload) {
        long ts = Instant.now().getEpochSecond();
        String sig = HmacUtils.hmacSha256Hex(STRIPE_SECRET, ts + "." + payload);
        return "t=" + ts + ",v1=" + sig;
    }
}