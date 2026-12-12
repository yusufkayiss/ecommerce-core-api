package com.ecommerce.api.controller;

import com.ecommerce.api.service.webhook.PaymentWebhookProcessorService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/webhooks/payments")
@RequiredArgsConstructor
@Tag(name = "Payment Webhooks", description = "Stripe ve iyzico HMAC-SHA256 imzalı asenkron ödeme bildirimleri")
public class PaymentWebhookController {

    private final PaymentWebhookProcessorService webhookProcessorService;

    @PostMapping("/stripe")
    @Operation(summary = "Stripe Sandbox Webhook karşılayıcı (Stripe-Signature HMAC-SHA256)")
    public ResponseEntity<Map<String, String>> handleStripeWebhook(
            @RequestBody String rawPayload,
            @RequestHeader(value = "Stripe-Signature", required = false) String stripeSignature
    ) {
        boolean processed = webhookProcessorService.processWebhook("STRIPE", rawPayload, stripeSignature);

        return ResponseEntity.ok(Map.of(
                "provider", "STRIPE",
                "status", processed ? "PROCESSED" : "DUPLICATE_IGNORED"
        ));
    }

    @PostMapping("/iyzico")
    @Operation(summary = "iyzico Sandbox Webhook karşılayıcı (X-IYZ-Signature-V3 HMAC-SHA256)")
    public ResponseEntity<Map<String, String>> handleIyzicoWebhook(
            @RequestBody String rawPayload,
            @RequestHeader(value = "X-IYZ-Signature-V3", required = false) String iyzicoSignature
    ) {
        boolean processed = webhookProcessorService.processWebhook("IYZICO", rawPayload, iyzicoSignature);

        return ResponseEntity.ok(Map.of(
                "provider", "IYZICO",
                "status", processed ? "PROCESSED" : "DUPLICATE_IGNORED"
        ));
    }
}