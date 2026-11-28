package com.ecommerce.api.listener;

import com.ecommerce.api.config.RabbitMQConfig;
import com.ecommerce.api.dto.event.PaymentCompletedEvent;
import com.ecommerce.api.dto.event.PaymentFailedEvent;
import com.ecommerce.api.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentEventListener {

    private final OrderService orderService;

    @RabbitListener(queues = RabbitMQConfig.QUEUE_PAYMENT_COMPLETED)
    public void handlePaymentCompleted(PaymentCompletedEvent event) {
        log.info("Ödeme tamamlandı eventi alındı. orderId={}, paymentId={}", event.orderId(), event.paymentId());
        orderService.completeOrderPayment(event.orderId());
    }

    @RabbitListener(queues = RabbitMQConfig.QUEUE_PAYMENT_FAILED)
    public void handlePaymentFailed(PaymentFailedEvent event) {
        log.warn("Ödeme başarısız eventi alındı, stok iadesi başlatılıyor. orderId={}, reason={}", event.orderId(), event.reason());
        orderService.cancelOrderAndRestoreStock(event.orderId(), event.reason());
    }
}