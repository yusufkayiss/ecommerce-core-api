package com.ecommerce.api.service.impl;

import com.ecommerce.api.config.RabbitMQConfig;
import com.ecommerce.api.dto.event.OrderCreatedEvent;
import com.ecommerce.api.dto.response.OrderItemResponse;
import com.ecommerce.api.dto.response.OrderResponse;
import com.ecommerce.api.entity.*;
import com.ecommerce.api.exception.ResourceNotFoundException;
import com.ecommerce.api.exception.BadRequestException;
import com.ecommerce.api.exception.InsufficientStockException;
import com.ecommerce.api.repository.CartRepository;
import com.ecommerce.api.repository.OrderRepository;
import com.ecommerce.api.repository.OutboxEventRepository;
import com.ecommerce.api.repository.ProductRepository;
import com.ecommerce.api.service.IdempotencyService;
import com.ecommerce.api.service.OrderService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class OrderServiceImpl implements OrderService {

    private static final int MAX_CONCURRENCY_RETRIES = 3;

    private final OrderRepository orderRepository;
    private final CartRepository cartRepository;
    private final ProductRepository productRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final IdempotencyService idempotencyService;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final CacheManager cacheManager;
    private final Tracer tracer;
    private final Propagator propagator;

    @Override
    @Transactional
    public OrderResponse createOrder(Long userId) {
        return executeCreateOrder(userId);
    }

    @Override
    public OrderResponse createOrder(Long userId, String idempotencyKey) {
        return idempotencyService.execute(
                "orders",
                userId,
                idempotencyKey,
                OrderResponse.class,
                () -> executeCreateOrderWithRetry(userId)
        );
    }

    private OrderResponse executeCreateOrderWithRetry(Long userId) {
        for (int attempt = 1; attempt <= MAX_CONCURRENCY_RETRIES; attempt++) {
            try {
                return transactionTemplate.execute(status -> executeCreateOrder(userId));
            } catch (ConcurrencyFailureException ex) {
                if (attempt == MAX_CONCURRENCY_RETRIES) {
                    throw ex;
                }
            }
        }
        throw new IllegalStateException("Sipariş oluşturma yeniden deneme limiti aşıldı");
    }

    private OrderResponse executeCreateOrder(Long userId) {
        Cart cart = cartRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Sepet bulunamadı"));

        if (cart.getItems().isEmpty()) {
            throw new BadRequestException("Boş sepet ile sipariş oluşturulamaz");
        }

        Order order = Order.builder()
                .user(cart.getUser())
                .status(OrderStatus.PENDING)
                .items(new ArrayList<>())
                .build();

        BigDecimal totalAmount = BigDecimal.ZERO;

        // Deterministik kilit sırası (productId artan) ile AB-BA deadlock riskini önle
        List<CartItem> sortedItems = new ArrayList<>(cart.getItems());
        sortedItems.sort(Comparator.comparing(item -> item.getProduct().getId()));

        for (CartItem cartItem : sortedItems) {
            Product product = cartItem.getProduct();

            // Atomik koşullu stok düşümü: eşzamanlı isteklerde overselling önlenir
            int updated = productRepository.decrementStock(product.getId(), cartItem.getQuantity());
            if (updated == 0) {
                throw new InsufficientStockException("Stok yetersiz: " + product.getName());
            }

            BigDecimal itemTotalPrice = product.getPrice().multiply(BigDecimal.valueOf(cartItem.getQuantity()));
            totalAmount = totalAmount.add(itemTotalPrice);

            OrderItem orderItem = OrderItem.builder()
                    .order(order)
                    .product(product)
                    .quantity(cartItem.getQuantity())
                    .price(product.getPrice())
                    .build();

            order.getItems().add(orderItem);
        }

        order.setTotalAmount(totalAmount);
        Order savedOrder = orderRepository.save(order);

        // Sepeti Temizleme
        cart.getItems().clear();
        cartRepository.save(cart);

        // Transactional Outbox: Sipariş ile aynı DB transaction'ında Outbox tablosuna kayıt
        OrderCreatedEvent orderCreatedEvent = new OrderCreatedEvent(
                savedOrder.getId(),
                savedOrder.getUser().getEmail(),
                savedOrder.getTotalAmount(),
                LocalDateTime.now()
        );

        OutboxEvent outboxEvent = OutboxEvent.builder()
                .aggregateType("ORDER")
                .aggregateId(String.valueOf(savedOrder.getId()))
                .eventType("OrderCreatedEvent")
                .exchangeName(RabbitMQConfig.EXCHANGE_ORDER)
                .routingKey(RabbitMQConfig.ROUTING_KEY_ORDER_CREATED)
                .payload(serializeEvent(orderCreatedEvent))
                .traceContext(captureTraceContext())
                .status(OutboxStatus.PENDING)
                .build();

        outboxEventRepository.save(outboxEvent);

        evictProductCaches();

        return mapToResponse(savedOrder);
    }

    private void evictProductCaches() {
        List.of("product", "products", "products_by_category").forEach(cacheName -> {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        });
    }

    private String captureTraceContext() {
        try {
            if (tracer == null || propagator == null || tracer.currentSpan() == null) {
                return null;
            }
            Map<String, String> carrier = new LinkedHashMap<>();
            propagator.inject(tracer.currentSpan().context(), carrier, Map::put);
            return carrier.isEmpty() ? null : objectMapper.writeValueAsString(carrier);
        } catch (Exception e) {
            return null;
        }
    }

    private String serializeEvent(Object event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Outbox event JSON formatına dönüştürülemedi", e);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse getOrderById(Long userId, Long orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Sipariş bulunamadı: " + orderId));

        if (!order.getUser().getId().equals(userId)) {
            throw new ResourceNotFoundException("Bu siparişi görüntüleme yetkiniz yok");
        }

        return mapToResponse(order);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getUserOrders(Long userId) {
        return orderRepository.findByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(this::mapToResponse)
                .toList();
    }

    @Override
    @Transactional
    public OrderResponse updateOrderStatus(Long orderId, OrderStatus status) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Sipariş bulunamadı: " + orderId));

        order.setStatus(status);
        Order updatedOrder = orderRepository.save(order);
        return mapToResponse(updatedOrder);
    }

    @Override
    @Transactional
    public void completeOrderPayment(Long orderId) {
        int updated = orderRepository.transitionStatus(orderId, OrderStatus.COMPLETED, OrderStatus.CANCELLED);
        if (updated == 1) {
            return;
        }

        OrderStatus currentStatus = orderRepository.findStatusById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Sipariş bulunamadı: " + orderId));

        if (currentStatus == OrderStatus.COMPLETED) {
            return;
        }

        if (currentStatus == OrderStatus.CANCELLED) {
            throw new IllegalStateException("İptal edilmiş sipariş tamamlanamaz: " + orderId);
        }
    }

    @Override
    @Transactional
    public void cancelOrderAndRestoreStock(Long orderId, String reason) {
        Order order = orderRepository.findWithItemsById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Sipariş bulunamadı: " + orderId));

        int updated = orderRepository.transitionStatus(orderId, OrderStatus.CANCELLED, OrderStatus.COMPLETED);
        if (updated == 0) {
            OrderStatus currentStatus = orderRepository.findStatusById(orderId)
                    .orElseThrow(() -> new ResourceNotFoundException("Sipariş bulunamadı: " + orderId));
            if (currentStatus == OrderStatus.CANCELLED) {
                return;
            }
            if (currentStatus == OrderStatus.COMPLETED) {
                throw new IllegalStateException("Tamamlanmış sipariş iptal edilemez: " + orderId);
            }
            return;
        }

        // Çift iade ve deadlock riskini önleyerek atomik stok iadesi
        List<OrderItem> sortedItems = new ArrayList<>(order.getItems());
        sortedItems.sort(Comparator.comparing(item -> item.getProduct().getId()));

        for (OrderItem item : sortedItems) {
            productRepository.incrementStock(item.getProduct().getId(), item.getQuantity());
        }

        evictProductCaches();
    }

    private OrderResponse mapToResponse(Order order) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
                .map(item -> OrderItemResponse.builder()
                        .id(item.getId())
                        .productId(item.getProduct().getId())
                        .productName(item.getProduct().getName())
                        .productSku(item.getProduct().getSku())
                        .price(item.getPrice())
                        .quantity(item.getQuantity())
                        .totalPrice(item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
                        .build())
                .toList();

        return OrderResponse.builder()
                .id(order.getId())
                .userId(order.getUser().getId())
                .totalAmount(order.getTotalAmount())
                .status(order.getStatus())
                .items(itemResponses)
                .createdAt(order.getCreatedAt())
                .build();
    }
}
