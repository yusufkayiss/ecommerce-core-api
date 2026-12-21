package com.ecommerce.api.producer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class OrderEventProducerTest {

    @Mock
    private RabbitTemplate rabbitTemplate;

    private OrderEventProducer producer;

    @BeforeEach
    void setUp() {
        producer = new OrderEventProducer(rabbitTemplate);
    }

    @Test
    @DisplayName("Publish islemi CorrelationData ile gonderilmeli ve broker ACK beklenmeli")
    void shouldWaitForBrokerAckWhenPublishing() {
        doAnswer(invocation -> {
            CorrelationData cd = invocation.getArgument(4);
            cd.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbitTemplate).convertAndSend(
                eq("order.exchange"),
                eq("order.created"),
                any(Object.class),
                any(MessagePostProcessor.class),
                any(CorrelationData.class)
        );

        producer.publish("order.exchange", "order.created", "payload", Map.of());

        verify(rabbitTemplate).convertAndSend(
                eq("order.exchange"),
                eq("order.created"),
                eq("payload"),
                any(MessagePostProcessor.class),
                any(CorrelationData.class)
        );
    }

    @Test
    @DisplayName("Broker NACK donerse exception firlatilmali (outbox retry icin)")
    void shouldThrowWhenBrokerNacks() {
        doAnswer(invocation -> {
            CorrelationData cd = invocation.getArgument(4);
            cd.getFuture().complete(new CorrelationData.Confirm(false, "broker disk full"));
            return null;
        }).when(rabbitTemplate).convertAndSend(
                eq("order.exchange"),
                eq("order.created"),
                any(Object.class),
                any(MessagePostProcessor.class),
                any(CorrelationData.class)
        );

        assertThatThrownBy(() -> producer.publish("order.exchange", "order.created", "payload", Map.of()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("NACK");
    }

    @Test
    @DisplayName("Mesaj unroutable olarak geri donerse (basic.return) exception firlatilmali")
    void shouldThrowWhenMessageIsReturnedAsUnroutable() {
        doAnswer(invocation -> {
            CorrelationData cd = invocation.getArgument(4);
            ReturnedMessage returned = new ReturnedMessage(
                    new Message(new byte[0], new MessageProperties()),
                    312,
                    "NO_ROUTE",
                    "order.exchange",
                    "missing.key"
            );
            cd.setReturned(returned);
            cd.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbitTemplate).convertAndSend(
                eq("order.exchange"),
                eq("missing.key"),
                any(Object.class),
                any(MessagePostProcessor.class),
                any(CorrelationData.class)
        );

        assertThatThrownBy(() -> producer.publish("order.exchange", "missing.key", "payload", Map.of()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("NO_ROUTE");
    }
}