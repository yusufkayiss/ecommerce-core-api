package com.ecommerce.api.service.webhook;

import com.ecommerce.api.dto.webhook.WebhookEventData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
public class StripeWebhookStrategy implements PaymentWebhookStrategy {

    private static final String EVENT_PAYMENT_SUCCEEDED = "payment_intent.succeeded";
    private static final String EVENT_PAYMENT_FAILED = "payment_intent.payment_failed";
    private static final Set<String> SUPPORTED_EVENT_TYPES = Set.of(
            EVENT_PAYMENT_SUCCEEDED,
            EVENT_PAYMENT_FAILED
    );

    private final ObjectMapper objectMapper;

    @Value("${application.payments.stripe.webhook-secret}")
    private String webhookSecret;

    @Value("${application.payments.stripe.tolerance-seconds:300}")
    private long toleranceSeconds;

    @Override
    public String getProviderName() {
        return "STRIPE";
    }

    @Override
    public WebhookEventData verifyAndParse(String rawPayload, String signatureHeader) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new WebhookSignatureException("Stripe-Signature header is missing.");
        }

        String timestamp = null;
        String v1Signature = null;

        for (String part : signatureHeader.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2) {
                if ("t".equals(kv[0])) {
                    timestamp = kv[1];
                } else if ("v1".equals(kv[0])) {
                    v1Signature = kv[1];
                }
            }
        }

        if (timestamp == null || v1Signature == null) {
            throw new WebhookSignatureException("Stripe-Signature format is invalid (missing t or v1).");
        }

        long eventTimestamp;
        try {
            eventTimestamp = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new WebhookSignatureException("Stripe timestamp is invalid.");
        }

        // Replay Attack korumasi (varsayilan 5 dakika tolerans)
        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - eventTimestamp) > toleranceSeconds) {
            throw new WebhookSignatureException("Stripe webhook timestamp expired (Replay attack protection).");
        }

        String signedPayload = timestamp + "." + rawPayload;
        String expectedSignature = HmacUtils.hmacSha256Hex(webhookSecret, signedPayload);

        if (!HmacUtils.secureEquals(expectedSignature, v1Signature)) {
            log.warn("Invalid Stripe webhook signature detected!");
            throw new WebhookSignatureException("Stripe webhook HMAC-SHA256 signature verification failed.");
        }

        try {
            JsonNode root = objectMapper.readTree(rawPayload);
            String eventId = root.path("id").asText();
            String eventType = root.path("type").asText();

            if (!SUPPORTED_EVENT_TYPES.contains(eventType)) {
                log.info("[STRIPE WEBHOOK] Desteklenmeyen olay tipi yoksayildi. eventId={}, type={}", eventId, eventType);
                return WebhookEventData.builder()
                        .provider(getProviderName())
                        .eventId(eventId)
                        .eventType(eventType)
                        .ignored(true)
                        .build();
            }

            JsonNode dataObj = root.path("data").path("object");
            Long orderId = dataObj.path("metadata").path("orderId").asLong();
            // Stripe tutari kurus/cent cinsinden (150000 = 1500.00) gonderir
            BigDecimal amount = BigDecimal.valueOf(dataObj.path("amount").asLong(), 2);
            boolean isSuccess = EVENT_PAYMENT_SUCCEEDED.equals(eventType);
            String failureReason = isSuccess
                    ? null
                    : dataObj.path("last_payment_error").path("message").asText("Stripe payment failed");

            return WebhookEventData.builder()
                    .provider(getProviderName())
                    .eventId(eventId)
                    .eventType(eventType)
                    .orderId(orderId)
                    .amount(amount)
                    .success(isSuccess)
                    .ignored(false)
                    .failureReason(failureReason)
                    .build();
        } catch (WebhookSignatureException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to parse Stripe webhook JSON: " + e.getMessage(), e);
        }
    }
}