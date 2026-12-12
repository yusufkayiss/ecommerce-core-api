package com.ecommerce.api.integration;

import com.ecommerce.api.AbstractIntegrationTest;
import com.ecommerce.api.consumer.OrderCreatedConsumer;
import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.dto.response.AuthenticationResponse;
import com.ecommerce.api.entity.Category;
import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.OrderStatus;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.CategoryRepository;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.service.webhook.HmacUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "outbox.relay.fixed-delay-ms=600000"})
@AutoConfigureMockMvc
class PaymentWebhookIntegrationTest extends AbstractIntegrationTest {

    @BeforeEach
    void disableAutoSimulate() {
        OrderCreatedConsumer.setAutoSimulateEnabled(false);
    }

    @AfterEach
    void restoreAutoSimulate() {
        OrderCreatedConsumer.setAutoSimulateEnabled(true);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Value("${application.payments.stripe.webhook-secret}")
    private String stripeWebhookSecret;

    @Value("${application.payments.iyzico.secret-key}")
    private String iyzicoSecretKey;

    @Test
    @DisplayName("Stripe Webhook: Geçerli HMAC-SHA256 imzası siparişi COMPLETED yapmalı ve mükerrer webhook Redis tarafından engellenmeli")
    void shouldVerifyStripeSignatureProcessSagaAndEnforceIdempotency() throws Exception {
        long orderId = createTestOrder(new BigDecimal("1500.00"), 10, 1);

        String eventId = "evt_stripe_" + UUID.randomUUID();
        String payload = """
                {
                  "id": "%s",
                  "type": "payment_intent.succeeded",
                  "data": {
                    "object": {
                      "amount": 150000,
                      "metadata": {
                        "orderId": "%d"
                      }
                    }
                  }
                }
                """.formatted(eventId, orderId);

        long timestamp = Instant.now().getEpochSecond();
        String signature = HmacUtils.hmacSha256Hex(stripeWebhookSecret, timestamp + "." + payload);
        String stripeHeader = "t=" + timestamp + ",v1=" + signature;

        // 1. İlk geçerli Stripe webhook isteği -> PROCESSED
        mockMvc.perform(post("/api/v1/webhooks/payments/stripe")
                        .header("Stripe-Signature", stripeHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("STRIPE"))
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        // 2. RabbitMQ Saga akışı sonunda sipariş COMPLETED olmalı
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            Order order = orderRepository.findById(orderId).orElseThrow();
            assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        });

        // 3. Aynı eventId ile tekrar gelen webhook -> Redis SETNX yakalamalı (DUPLICATE_IGNORED)
        mockMvc.perform(post("/api/v1/webhooks/payments/stripe")
                        .header("Stripe-Signature", stripeHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DUPLICATE_IGNORED"));
    }

    @Test
    @DisplayName("Stripe Webhook Güvenlik: Sahte imza ve süresi dolmuş timestamp (Replay Attack) 401 dönmeli")
    void shouldRejectInvalidOrExpiredStripeWebhook() throws Exception {
        String payload = "{\"id\":\"evt_fake\",\"type\":\"payment_intent.succeeded\"}";
        long now = Instant.now().getEpochSecond();

        // Sahte imza -> 401 Unauthorized
        mockMvc.perform(post("/api/v1/webhooks/payments/stripe")
                        .header("Stripe-Signature", "t=" + now + ",v1=deadbeef123456")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        // 10 dakika eski timestamp ile geçerli imza (Replay Attack) -> 401 Unauthorized
        long expiredTs = now - 600;
        String validOldSig = HmacUtils.hmacSha256Hex(stripeWebhookSecret, expiredTs + "." + payload);
        mockMvc.perform(post("/api/v1/webhooks/payments/stripe")
                        .header("Stripe-Signature", "t=" + expiredTs + ",v1=" + validOldSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("iyzico Webhook + Saga Compensation: Başarısız ödeme bildirimi siparişi CANCELLED yapıp stoğu iade etmeli")
    void shouldCompensateOrderAndStockWhenIyzicoWebhookFails() throws Exception {
        Category category = categoryRepository.save(Category.builder()
                .name("Iyzico-Cat-" + UUID.randomUUID())
                .description("Webhook test")
                .build());

        Product product = productRepository.save(Product.builder()
                .name("Gaming Monitor")
                .description("4K 144Hz")
                .price(new BigDecimal("500.00"))
                .stockQuantity(10)
                .sku("SKU-IYZ-" + UUID.randomUUID())
                .category(category)
                .build());

        long orderId = createOrderForProduct(product.getId(), 2);
        // Sipariş sonrası stok 10 -> 8 düşmüş olmalı
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(8);

        String iyziEventType = "PAYMENT_API";
        String iyziPaymentId = "iyz_" + UUID.randomUUID();
        String paymentConversationId = String.valueOf(orderId);
        String status = "FAILURE";

        String payload = """
                {
                  "iyziEventType": "%s",
                  "iyziPaymentId": "%s",
                  "paymentConversationId": "%s",
                  "status": "%s",
                  "paidPrice": "1000.00",
                  "errorMessage": "Kart limiti yetersiz"
                }
                """.formatted(iyziEventType, iyziPaymentId, paymentConversationId, status);

        String dataToSign = iyzicoSecretKey + iyziEventType + iyziPaymentId + paymentConversationId + status;
        String signatureV3 = HmacUtils.hmacSha256Hex(iyzicoSecretKey, dataToSign);

        mockMvc.perform(post("/api/v1/webhooks/payments/iyzico")
                        .header("X-IYZ-Signature-V3", signatureV3)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("IYZICO"))
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        // RabbitMQ PaymentFailedEvent sonrası sipariş CANCELLED, stok tekrar 10 olmalı
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            Order cancelledOrder = orderRepository.findById(orderId).orElseThrow();
            assertThat(cancelledOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);

            Product restoredProduct = productRepository.findById(product.getId()).orElseThrow();
            assertThat(restoredProduct.getStockQuantity()).isEqualTo(10);
        });
    }

    private long createTestOrder(BigDecimal price, int initialStock, int quantity) throws Exception {
        Category category = categoryRepository.save(Category.builder()
                .name("Webhook-Cat-" + UUID.randomUUID())
                .description("Test")
                .build());

        Product product = productRepository.save(Product.builder()
                .name("Webhook Product")
                .description("Test")
                .price(price)
                .stockQuantity(initialStock)
                .sku("SKU-WH-" + UUID.randomUUID())
                .category(category)
                .build());

        return createOrderForProduct(product.getId(), quantity);
    }

    private long createOrderForProduct(Long productId, int quantity) throws Exception {
        RegisterRequest registerRequest = RegisterRequest.builder()
                .firstName("Yusuf")
                .lastName("Kayis")
                .email("wh-" + UUID.randomUUID() + "@ecommerce.com")
                .password("SecurePass123!")
                .build();

        MvcResult authResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isOk())
                .andReturn();

        String bearerToken = "Bearer " + objectMapper.readValue(
                authResult.getResponse().getContentAsString(),
                AuthenticationResponse.class
        ).getToken();

        AddToCartRequest cartRequest = new AddToCartRequest();
        cartRequest.setProductId(productId);
        cartRequest.setQuantity(quantity);

        mockMvc.perform(post("/api/v1/cart/items")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cartRequest)))
                .andExpect(status().isOk());

        MvcResult orderResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .header("Idempotency-Key", "idem-wh-" + UUID.randomUUID()))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("id").asLong();
    }
}