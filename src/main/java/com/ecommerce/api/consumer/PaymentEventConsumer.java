package com.ecommerce.api.consumer;
import java.util.Map;
import java.util.Locale;
import java.util.HashMap;
import java.util.Collections;
import java.nio.charset.StandardCharsets;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.annotation.Headers;
import org.springframework.beans.factory.annotation.Autowired;
import io.micrometer.tracing.propagation.Propagator;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.Span;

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
public class PaymentEventConsumer {

    private final OrderService orderService;
    private final Tracer tracer;
    private final Propagator propagator;

    public PaymentEventConsumer(OrderService orderService) {
        this(orderService, null, null);
    }

    @Autowired
    public PaymentEventConsumer(OrderService orderService, Tracer tracer, Propagator propagator) {
        this.orderService = orderService;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public void handlePaymentCompleted(PaymentCompletedEvent event) {
        handlePaymentCompleted(event, Collections.emptyMap());
    }

    @RabbitListener(queues = RabbitMQConfig.QUEUE_PAYMENT_COMPLETED)
    public void handlePaymentCompleted(
            @Payload PaymentCompletedEvent event,
            @Headers Map<String, Object> headers) {
        Span consumerSpan = startConsumerSpan(RabbitMQConfig.QUEUE_PAYMENT_COMPLETED, headers);
        try (Tracer.SpanInScope ignored = (consumerSpan != null ? tracer.withSpan(consumerSpan) : null)) {
            log.info("\u00d6deme tamamland\u0131 eventi al\u0131nd\u0131. orderId={}, paymentId={}",
                    event.orderId(), event.paymentId());
            orderService.completeOrderPayment(event.orderId());
        } catch (Exception e) {
            if (consumerSpan != null) {
                consumerSpan.error(e);
            }
            log.error("PaymentCompletedEvent i\u015flenirken hata olu\u015ftu. orderId={}", event.orderId(), e);
            throw e;
        } finally {
            if (consumerSpan != null) {
                consumerSpan.end();
            }
        }
    }

    public void handlePaymentFailed(PaymentFailedEvent event) {
        handlePaymentFailed(event, Collections.emptyMap());
    }

    @RabbitListener(queues = RabbitMQConfig.QUEUE_PAYMENT_FAILED)
    public void handlePaymentFailed(
            @Payload PaymentFailedEvent event,
            @Headers Map<String, Object> headers) {
        Span consumerSpan = startConsumerSpan(RabbitMQConfig.QUEUE_PAYMENT_FAILED, headers);
        try (Tracer.SpanInScope ignored = (consumerSpan != null ? tracer.withSpan(consumerSpan) : null)) {
            log.warn("\u00d6deme ba\u015far\u0131s\u0131z eventi al\u0131nd\u0131, stok iadesi ba\u015flat\u0131l\u0131yor. orderId={}, reason={}",
                    event.orderId(), event.reason());
            orderService.cancelOrderAndRestoreStock(event.orderId(), event.reason());
            log.info("Sipari\u015f iptal edildi ve stoklar geri y\u00fcklendi. orderId={}", event.orderId());
        } catch (Exception e) {
            if (consumerSpan != null) {
                consumerSpan.error(e);
            }
            log.error("PaymentFailedEvent telafi ak\u0131\u015f\u0131 s\u0131ras\u0131nda hata olu\u015ftu. orderId={}",
                    event.orderId(), e);
            throw e;
        } finally {
            if (consumerSpan != null) {
                consumerSpan.end();
            }
        }
    }

    private Span startConsumerSpan(String queueName, Map<String, Object> headers) {
        if (tracer == null || propagator == null) {
            return null;
        }
        Map<String, String> carrier = extractHeaders(headers);
        boolean hasTraceHeader = carrier.containsKey("traceparent")
                || carrier.containsKey("b3")
                || carrier.containsKey("x-b3-traceid");
        Span.Builder spanBuilder = hasTraceHeader
                ? propagator.extract(carrier, Map::get)
                : tracer.spanBuilder();

        return spanBuilder
                .name("consume " + queueName)
                .kind(Span.Kind.CONSUMER)
                .tag("messaging.system", "rabbitmq")
                .tag("messaging.destination", queueName)
                .start();
    }

    private Map<String, String> extractHeaders(Map<String, Object> headers) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> carrier = new HashMap<>();
        headers.forEach((key, value) -> {
            if (key != null && value != null) {
                String strValue = (value instanceof byte[] bytes)
                        ? new String(bytes, StandardCharsets.UTF_8)
                        : value.toString();
                carrier.put(key.toLowerCase(Locale.ROOT), strValue);
            }
        });
        return carrier;
    }
}