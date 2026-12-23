package com.ecommerce.api.service;

import com.ecommerce.api.AbstractIntegrationTest;
import com.ecommerce.api.dto.response.ProductResponse;
import com.ecommerce.api.entity.Category;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.document.ProductDocument;
import com.ecommerce.api.repository.ProductSearchRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.query.Query;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "outbox.relay.fixed-delay-ms=600000"
})
class Resilience4jCircuitBreakerTest extends AbstractIntegrationTest {

    @Autowired
    private ProductSearchService productSearchService;

    @Autowired
    private PaymentGatewayService paymentGatewayService;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @MockitoBean
    private ElasticsearchOperations elasticsearchOperations;

    @MockitoBean
    private ProductSearchRepository productSearchRepository;

    @MockitoBean
    private ProductRepository productRepository;

    @MockitoBean
    private OrderService orderService;

    @BeforeEach
    void resetCircuitBreakers() {
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void shouldFallbackToPostgresAndOpenCircuitWhenElasticsearchSearchFails() {
        Pageable pageable = PageRequest.of(0, 10);
        Category category = Category.builder().id(1L).name("Elektronik").build();
        Product fallbackProduct = Product.builder()
                .id(101L)
                .name("Fallback Laptop")
                .description("PostgreSQL üzerinden geldi")
                .price(new BigDecimal("25000.00"))
                .stockQuantity(5)
                .sku("SKU-FB-101")
                .category(category)
                .build();

        when(elasticsearchOperations.search(any(Query.class), eq(ProductDocument.class)))
                .thenThrow(new RuntimeException("Elasticsearch connection refused"));

        when(productRepository.searchFallback(any(), any(), any(), any(), anyBoolean(), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(fallbackProduct), pageable, 1));

        CircuitBreaker searchCb = circuitBreakerRegistry.circuitBreaker("elasticsearchSearch");
        assertThat(searchCb.getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        Page<ProductResponse> result = null;
        for (int i = 0; i < 3; i++) {
            result = productSearchService.searchProducts("Laptop", null, null, null, false, pageable);
        }

        assertThat(result).isNotNull();
        assertThat(result.getTotalElements()).isEqualTo(1);
        assertThat(result.getContent().get(0).getName()).isEqualTo("Fallback Laptop");
        assertThat(searchCb.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void shouldTriggerFallbackWhenElasticsearchSyncFails() {
        Category category = Category.builder().id(1L).name("Elektronik").build();
        Product product = Product.builder()
                .id(202L)
                .name("Test Telefon")
                .description("Açıklama")
                .price(new BigDecimal("15000.00"))
                .stockQuantity(10)
                .sku("SKU-202")
                .category(category)
                .build();

        when(productSearchRepository.save(any()))
                .thenThrow(new RuntimeException("Elasticsearch index timeout"));

        productSearchService.indexProduct(product);

        verify(productSearchRepository, times(2)).save(any());
    }

    @Test
    void shouldTimeoutAndTriggerSagaCompensationWhenPaymentIsSlow() throws ExecutionException, InterruptedException {
        Long orderId = 500L;
        BigDecimal amount = new BigDecimal("1250.00");

        String result = paymentGatewayService
                .processPayment(orderId, amount, true, false)
                .get();

        assertThat(result).isEqualTo("FALLBACK_CANCELLED");
        verify(orderService, times(1)).cancelOrderAndRestoreStock(eq(orderId), contains("Fallback"));
    }
}