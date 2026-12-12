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

@Slf4j
@Component
@RequiredArgsConstructor
public class StripeWebhookStrategy implements PaymentWebhookStrategy {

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
            throw new WebhookSignatureException("Stripe-Signature başlığı eksik.");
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
            throw new WebhookSignatureException("Stripe-Signature formatı geçersiz (t veya v1 eksik).");
        }

        long eventTimestamp;
        try {
            eventTimestamp = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new WebhookSignatureException("Stripe zaman damgası geçersiz.");
        }

        // Replay Attack koruması (varsayılan 5 dakika tolerans)
        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - eventTimestamp) > toleranceSeconds) {
            throw new WebhookSignatureException("Stripe webhook zaman damgası süresi dolmuş (Replay attack koruması).");
        }

        String signedPayload = timestamp + "." + rawPayload;
        String expectedSignature = HmacUtils.hmacSha256Hex(webhookSecret, signedPayload);

        if (!HmacUtils.secureEquals(expectedSignature, v1Signature)) {
            log.warn("Geçersiz Stripe webhook imzası tespit edildi!");
            throw new WebhookSignatureException("Stripe webhook HMAC-SHA256 imzası doğrulanamadı.");
        }

        try {
            JsonNode root = objectMapper.readTree(rawPayload);
            String eventId = root.path("id").asText();
            String eventType = root.path("type").asText();
            JsonNode dataObj = root.path("data").path("object");

            Long orderId = dataObj.path("metadata").path("orderId").asLong();
            // Stripe tutarı kuruş/cent cinsinden (150000 = 1500.00) gönderir
            BigDecimal amount = BigDecimal.valueOf(dataObj.path("amount").asLong(), 2);
            boolean isSuccess = "payment_intent.succeeded".equals(eventType);
            String failureReason = isSuccess
                    ? null
                    : dataObj.path("last_payment_error").path("message").asText("Stripe ödeme başarısız");

            return WebhookEventData.builder()
                    .provider(getProviderName())
                    .eventId(eventId)
                    .orderId(orderId)
                    .amount(amount)
                    .success(isSuccess)
                    .failureReason(failureReason)
                    .build();
        } catch (WebhookSignatureException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Stripe webhook JSON ayrıştırılamadı: " + e.getMessage(), e);
        }
    }
}