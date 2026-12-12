package com.ecommerce.api.service.webhook;

import com.ecommerce.api.dto.webhook.WebhookEventData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Slf4j
@Component
@RequiredArgsConstructor
public class IyzicoWebhookStrategy implements PaymentWebhookStrategy {

    private final ObjectMapper objectMapper;

    @Value("${application.payments.iyzico.secret-key}")
    private String secretKey;

    @Override
    public String getProviderName() {
        return "IYZICO";
    }

    @Override
    public WebhookEventData verifyAndParse(String rawPayload, String signatureHeader) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new WebhookSignatureException("X-IYZ-Signature-V3 başlığı eksik.");
        }

        try {
            JsonNode root = objectMapper.readTree(rawPayload);
            String iyziEventType = root.path("iyziEventType").asText();
            String iyziPaymentId = root.path("iyziPaymentId").asText();
            String paymentConversationId = root.path("paymentConversationId").asText();
            String status = root.path("status").asText();

            // iyzico V3 imza formülü: HMACSHA256(secretKey + iyziEventType + iyziPaymentId + paymentConversationId + status)
            String dataToSign = secretKey + iyziEventType + iyziPaymentId + paymentConversationId + status;
            String expectedSignature = HmacUtils.hmacSha256Hex(secretKey, dataToSign);

            if (!HmacUtils.secureEquals(expectedSignature, signatureHeader.trim())) {
                log.warn("Geçersiz iyzico X-IYZ-Signature-V3 imzası tespit edildi! paymentId={}", iyziPaymentId);
                throw new WebhookSignatureException("iyzico webhook HMAC-SHA256 imzası doğrulanamadı.");
            }

            Long orderId = Long.parseLong(paymentConversationId);
            BigDecimal amount = root.has("paidPrice")
                    ? new BigDecimal(root.path("paidPrice").asText())
                    : BigDecimal.ZERO;
            boolean isSuccess = "SUCCESS".equalsIgnoreCase(status);
            String failureReason = isSuccess
                    ? null
                    : root.path("errorMessage").asText("iyzico ödeme reddedildi (" + status + ")");

            return WebhookEventData.builder()
                    .provider(getProviderName())
                    .eventId(iyziPaymentId + ":" + status)
                    .orderId(orderId)
                    .amount(amount)
                    .success(isSuccess)
                    .failureReason(failureReason)
                    .build();
        } catch (WebhookSignatureException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("iyzico webhook payload geçersiz: " + e.getMessage(), e);
        }
    }
}