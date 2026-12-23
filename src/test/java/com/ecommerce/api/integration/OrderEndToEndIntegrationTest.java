package com.ecommerce.api.integration;

import org.springframework.test.context.TestPropertySource;

import com.ecommerce.api.AbstractIntegrationTest;
import com.ecommerce.api.config.RabbitMQConfig;
import com.ecommerce.api.dto.event.PaymentFailedEvent;
import com.ecommerce.api.dto.request.AddToCartRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.dto.response.AuthenticationResponse;
import com.ecommerce.api.entity.Category;
import com.ecommerce.api.entity.Order;
import com.ecommerce.api.entity.OrderStatus;
import com.ecommerce.api.entity.OutboxEvent;
import com.ecommerce.api.entity.OutboxStatus;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.CategoryRepository;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.repository.OutboxEventRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.service.OutboxRelayService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "outbox.relay.fixed-delay-ms=600000"
})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestPropertySource(properties = "payments.simulator.enabled=true")
class OrderEndToEndIntegrationTest extends AbstractIntegrationTest {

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

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxRelayService outboxRelayService;

    @MockitoSpyBean
    private RabbitTemplate rabbitTemplate;

    @Test
    @org.junit.jupiter.api.Order(1)
    @DisplayName("Flyway + Auth + Cart + Idempotent Order + Outbox + RabbitMQ + Saga Onay uçtan uca doğrulanmalı")
    void shouldExecuteFullOrderFlowWithIdempotencyAndOutboxDelivery() throws Exception {
        // 1. Kullanıcı kaydı ve JWT alımı
        String bearerToken = registerAndGetBearerToken();

        // 2. Kategori ve ürün hazırlığı
        Category category = categoryRepository.save(Category.builder()
                .name("Electronics-" + UUID.randomUUID())
                .description("Test electronics")
                .build());

        Product product = productRepository.save(Product.builder()
                .name("Enterprise Laptop")
                .description("High performance workstation")
                .price(new BigDecimal("1500.00"))
                .stockQuantity(10)
                .sku("SKU-" + UUID.randomUUID())
                .category(category)
                .build());

        // 3. Sepete 2 adet ürün ekle
        AddToCartRequest cartRequest = new AddToCartRequest();
        cartRequest.setProductId(product.getId());
        cartRequest.setQuantity(2);

        mockMvc.perform(post("/api/v1/cart/items")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cartRequest)))
                .andExpect(status().isOk());

        // 4. Idempotency-Key ile ilk sipariş oluşturma
        String idempotencyKey = "idem-e2e-" + UUID.randomUUID();

        MvcResult firstOrderResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .header("Idempotency-Key", idempotencyKey))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode firstOrderJson = objectMapper.readTree(firstOrderResult.getResponse().getContentAsString());
        long createdOrderId = firstOrderJson.get("id").asLong();

        // Stok 10 -> 8 düşmüş olmalı
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(8);

        // Outbox tablosunda PENDING kayıt oluşmuş olmalı
        List<OutboxEvent> pendingEvents = outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        assertThat(pendingEvents).anyMatch(e -> e.getAggregateId().equals(String.valueOf(createdOrderId)));

        // 5. Aynı Idempotency-Key ile tekrar sipariş isteği (mükerrer işlem koruması)
        MvcResult duplicateOrderResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .header("Idempotency-Key", idempotencyKey))
                .andReturn();

        assertThat(duplicateOrderResult.getResponse().getStatus()).isIn(200, 201);
        JsonNode duplicateOrderJson = objectMapper.readTree(duplicateOrderResult.getResponse().getContentAsString());
        assertThat(duplicateOrderJson.get("id").asLong()).isEqualTo(createdOrderId);
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(8);

        // 6. Outbox Relay çalıştır
        outboxRelayService.processPendingEvents();

        List<OutboxEvent> remainingPending = outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        assertThat(remainingPending).noneMatch(e -> e.getAggregateId().equals(String.valueOf(createdOrderId)));

        // 7. RabbitMQ'ya mesajın atıldığını doğrula
        ArgumentCaptor<Object> messageCaptor = ArgumentCaptor.forClass(Object.class);
        verify(rabbitTemplate, timeout(15000).atLeastOnce()).convertAndSend(
                eq(RabbitMQConfig.EXCHANGE_ORDER),
                eq(RabbitMQConfig.ROUTING_KEY_ORDER_CREATED),
                messageCaptor.capture(),
                any(MessagePostProcessor.class),
                any(CorrelationData.class)
        );
        assertThat(messageCaptor.getValue().toString()).contains(String.valueOf(createdOrderId), "3000.00");

        // 8. Gerçek RabbitMQ Consumer akışı sonunda siparişin COMPLETED durumuna geçtiğini doğrula
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Order completedOrder = orderRepository.findById(createdOrderId).orElseThrow();
            assertThat(completedOrder.getStatus()).isEqualTo(OrderStatus.COMPLETED);
        });
    }

    @Test
    @org.junit.jupiter.api.Order(2)
    @DisplayName("Saga Compensation: Ödeme başarısız olduğunda sipariş CANCELLED olmalı ve stok otomatik iade edilmeli")
    void shouldCompensateStockAndCancelOrderWhenPaymentFails() throws Exception {
        // 1. Kullanıcı kaydı ve ürün hazırlığı
        String bearerToken = registerAndGetBearerToken();

        Category category = categoryRepository.save(Category.builder()
                .name("Saga-Cat-" + UUID.randomUUID())
                .description("Saga compensation test category")
                .build());

        Product product = productRepository.save(Product.builder()
                .name("Mechanical Keyboard")
                .description("RGB Wireless Keyboard")
                .price(new BigDecimal("250.00"))
                .stockQuantity(10)
                .sku("SKU-SAGA-" + UUID.randomUUID())
                .category(category)
                .build());

        // 2. Sepete 3 adet ürün ekle ve sipariş oluştur
        AddToCartRequest cartRequest = new AddToCartRequest();
        cartRequest.setProductId(product.getId());
        cartRequest.setQuantity(3);

        mockMvc.perform(post("/api/v1/cart/items")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cartRequest)))
                .andExpect(status().isOk());

        MvcResult orderResult = mockMvc.perform(post("/api/v1/orders")
                        .header(HttpHeaders.AUTHORIZATION, bearerToken)
                        .header("Idempotency-Key", "idem-saga-" + UUID.randomUUID()))
                .andExpect(status().isCreated())
                .andReturn();

        long orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("id").asLong();

        // Sipariş sonrası stok 10 -> 7 düşmüş olmalı
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(7);

        // 3. Gerçek RabbitMQ Payment Exchange üzerinden PaymentFailedEvent yayınla
        PaymentFailedEvent failedEvent = new PaymentFailedEvent(
                orderId,
                "INSUFFICIENT_FUNDS",
                LocalDateTime.now()
        );
        rabbitTemplate.convertAndSend(
                RabbitMQConfig.EXCHANGE_PAYMENT,
                RabbitMQConfig.ROUTING_KEY_PAYMENT_FAILED,
                failedEvent
        );

        // 4. PaymentEventConsumer mesajı işleyince sipariş CANCELLED olmalı ve stok 7 -> 10 iade edilmeli
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Order cancelledOrder = orderRepository.findById(orderId).orElseThrow();
            assertThat(cancelledOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);

            Product restoredProduct = productRepository.findById(product.getId()).orElseThrow();
            assertThat(restoredProduct.getStockQuantity()).isEqualTo(10);
        });
    }

    private String registerAndGetBearerToken() throws Exception {
        RegisterRequest registerRequest = RegisterRequest.builder()
                .firstName("Yusuf")
                .lastName("Kayis")
                .email("e2e-" + UUID.randomUUID() + "@ecommerce.com")
                .password("SecurePass123!")
                .build();

        MvcResult authResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isOk())
                .andReturn();

        AuthenticationResponse authResponse = objectMapper.readValue(
                authResult.getResponse().getContentAsString(),
                AuthenticationResponse.class
        );
        return "Bearer " + authResponse.getToken();
    }
}