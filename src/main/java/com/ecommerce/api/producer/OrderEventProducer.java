package com.ecommerce.api.producer;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@Slf4j
public class OrderEventProducer {

    private static final long CONFIRM_TIMEOUT_SECONDS = 5L;

    private final RabbitTemplate rabbitTemplate;
    private final Tracer tracer;
    private final Propagator propagator;

    public OrderEventProducer(RabbitTemplate rabbitTemplate) {
        this(rabbitTemplate, null, null);
    }

    @Autowired
    public OrderEventProducer(RabbitTemplate rabbitTemplate, Tracer tracer, Propagator propagator) {
        this.rabbitTemplate = rabbitTemplate;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public void publish(String exchangeName, String routingKey, Object eventPayload) {
        publish(exchangeName, routingKey, eventPayload, Collections.emptyMap());
    }

    public void publish(String exchangeName, String routingKey, Object eventPayload, Map<String, String> traceHeaders) {
        MessagePostProcessor headerPostProcessor = message -> {
            if (traceHeaders != null) {
                traceHeaders.forEach((key, value) -> {
                    if (key != null && value != null) {
                        message.getMessageProperties().setHeader(key, value);
                    }
                });
            }
            if (tracer != null && propagator != null) {
                Span currentSpan = tracer.currentSpan();
                if (currentSpan != null) {
                    propagator.inject(currentSpan.context(), message.getMessageProperties(),
                            (props, key, value) -> props.setHeader(key, value));
                }
            }
            return message;
        };

        CorrelationData correlationData = new CorrelationData(UUID.randomUUID().toString());
        rabbitTemplate.convertAndSend(exchangeName, routingKey, eventPayload, headerPostProcessor, correlationData);

        CorrelationData.Confirm confirm;
        try {
            confirm = correlationData.getFuture().get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("RabbitMQ publisher confirm interrupted", e);
        } catch (Exception e) {
            throw new IllegalStateException("RabbitMQ publisher confirm failed: " + e.getMessage(), e);
        }

        if (correlationData.getReturned() != null) {
            ReturnedMessage returned = correlationData.getReturned();
            throw new IllegalStateException(String.format(
                    "RabbitMQ message returned as unroutable. exchange=%s, routingKey=%s, replyCode=%d, replyText=%s",
                    returned.getExchange(), returned.getRoutingKey(), returned.getReplyCode(), returned.getReplyText()
            ));
        }

        if (confirm == null || !confirm.isAck()) {
            throw new IllegalStateException("RabbitMQ broker NACK received. reason=" +
                    (confirm != null ? confirm.getReason() : "null confirm"));
        }
    }
}