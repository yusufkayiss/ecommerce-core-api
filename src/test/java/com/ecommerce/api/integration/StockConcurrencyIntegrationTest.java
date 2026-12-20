package com.ecommerce.api.integration;

import com.ecommerce.api.AbstractIntegrationTest;
import com.ecommerce.api.entity.Category;
import com.ecommerce.api.entity.Product;
import com.ecommerce.api.entity.User;
import com.ecommerce.api.exception.InsufficientStockException;
import com.ecommerce.api.repository.CategoryRepository;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.repository.UserRepository;
import com.ecommerce.api.service.CartService;
import com.ecommerce.api.service.OrderService;
import com.ecommerce.api.dto.request.AddToCartRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "outbox.relay.fixed-delay-ms=600000"
})
class StockConcurrencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private CartService cartService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("10 eşzamanlı sipariş 5 stok için yarıştığında yalnızca 5'i başarılı olmalı ve stok negatif olmamalı")
    void shouldPreventOversellingUnderConcurrentOrders() throws InterruptedException {
        int initialStock = 5;
        int concurrentUsers = 10;

        Category category = categoryRepository.save(Category.builder()
                .name("Concurrency-" + UUID.randomUUID())
                .description("Concurrency test category")
                .build());

        Product product = productRepository.save(Product.builder()
                .name("Limited Edition GPU")
                .description("High demand item")
                .price(new BigDecimal("999.99"))
                .stockQuantity(initialStock)
                .sku("SKU-CONC-" + UUID.randomUUID())
                .category(category)
                .build());

        List<Long> userIds = new ArrayList<>();
        for (int i = 0; i < concurrentUsers; i++) {
            User user = userRepository.save(User.builder()
                    .email("conc-" + i + "-" + UUID.randomUUID() + "@test.com")
                    .password(passwordEncoder.encode("Password123!"))
                    .firstName("Test")
                    .lastName("User" + i)
                    .build());

            AddToCartRequest cartRequest = new AddToCartRequest();
            cartRequest.setProductId(product.getId());
            cartRequest.setQuantity(1);
            cartService.addToCart(user.getId(), cartRequest);

            userIds.add(user.getId());
        }

        ExecutorService executor = Executors.newFixedThreadPool(concurrentUsers);
        CountDownLatch readyLatch = new CountDownLatch(concurrentUsers);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(concurrentUsers);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failureCount = new AtomicInteger(0);
        AtomicInteger unexpectedCount = new AtomicInteger(0);
        List<String> unexpectedErrors = new CopyOnWriteArrayList<>();

        for (Long userId : userIds) {
            executor.submit(() -> {
                readyLatch.countDown();
                try {
                    startLatch.await();
                    orderService.createOrder(userId, "idem-conc-" + UUID.randomUUID());
                    successCount.incrementAndGet();
                } catch (InsufficientStockException ex) {
                    failureCount.incrementAndGet();
                } catch (Exception ex) {
                    unexpectedCount.incrementAndGet();
                    Throwable root = ex;
                    while (root.getCause() != null) {
                        root = root.getCause();
                    }
                    unexpectedErrors.add(ex.getClass().getSimpleName() + ": " + ex.getMessage()
                            + (root != ex ? " | root=" + root.getClass().getSimpleName() + ": " + root.getMessage() : ""));
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        readyLatch.await(10, TimeUnit.SECONDS);
        startLatch.countDown();
        boolean finished = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertThat(finished).isTrue();
        assertThat(unexpectedErrors).as("Beklenmedik hatalar").isEmpty();
        assertThat(successCount.get()).isEqualTo(initialStock);
        assertThat(failureCount.get()).isEqualTo(concurrentUsers - initialStock);
        assertThat(unexpectedCount.get()).isZero();

        long createdOrders = orderRepository.findAll().stream()
                .filter(order -> userIds.contains(order.getUser().getId()))
                .count();
        assertThat(createdOrders).isEqualTo(initialStock);

        Product updatedProduct = productRepository.findById(product.getId()).orElseThrow();
        assertThat(updatedProduct.getStockQuantity()).isZero();
    }
}