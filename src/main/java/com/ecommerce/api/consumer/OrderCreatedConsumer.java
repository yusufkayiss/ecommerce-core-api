package com.ecommerce.api.consumer;

import com.ecommerce.api.config.RabbitMQConfig;
import com.ecommerce.api.dto.event.OrderCreatedEvent;
import com.ecommerce.api.dto.event.PaymentCompletedEvent;
import com.ecommerce.api.service.PaymentGatewayService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Component
@ConditionalOnProperty(name = "application.payments.auto-simulate-on-order", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class OrderCreatedConsumer {

    private final PaymentGatewayService paymentGatewayService;
    private final RabbitTemplate rabbitTemplate;

    @RabbitListener(queues = RabbitMQConfig.QUEUE_ORDER_CREATED)
    public void handleOrderCreated(OrderCreatedEvent event) {
        log.info("OrderCreatedEvent alındı, ödeme süreci başlatılıyor. orderId={}, amount={}",
                event.getOrderId(), event.getTotalAmount());

        String paymentResult = paymentGatewayService
                .processPayment(event.getOrderId(), event.getTotalAmount(), false, false)
                .join();

        if (paymentResult != null && !paymentResult.startsWith("FALLBACK_")) {
            Long paymentId = ThreadLocalRandom.current().nextLong(100_000L, 999_999L);

            PaymentCompletedEvent completedEvent = new PaymentCompletedEvent(
                    paymentId,
                    event.getOrderId(),
                    event.getTotalAmount(),
                    LocalDateTime.now()
            );

            rabbitTemplate.convertAndSend(
                    RabbitMQConfig.EXCHANGE_PAYMENT,
                    RabbitMQConfig.ROUTING_KEY_PAYMENT_COMPLETED,
                    completedEvent
            );
            log.info("Ödeme başarılı, PaymentCompletedEvent yayınlandı. orderId={}, paymentId={}, txnRef={}",
                    event.getOrderId(), paymentId, paymentResult);
        }
    }
}