package com.ecommerce.api.config;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.amqp.core.*;
import org.springframework.amqp.support.converter.Jackson2JavaTypeMapper;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String QUEUE_ORDER_CREATED = "order.created.queue";
    public static final String EXCHANGE_ORDER = "order.exchange";
    public static final String ROUTING_KEY_ORDER_CREATED = "order.created.routingKey";

    // DLQ ve DLX Sabitleri
    public static final String QUEUE_ORDER_DLQ = "order.created.dlq";
    public static final String EXCHANGE_ORDER_DLX = "order.dlx";
    public static final String ROUTING_KEY_ORDER_DLQ = "order.created.dlq.routingKey";

    // Ödeme Eventleri (payment-service'ten gelenler)
    public static final String EXCHANGE_PAYMENT = "payment.exchange";
    public static final String QUEUE_PAYMENT_COMPLETED = "payment.completed.queue";
    public static final String ROUTING_KEY_PAYMENT_COMPLETED = "payment.completed";
    public static final String QUEUE_PAYMENT_FAILED = "payment.failed.queue";
    public static final String ROUTING_KEY_PAYMENT_FAILED = "payment.failed";

    @Bean
    @ConditionalOnProperty(name = "payments.simulator.enabled", havingValue = "true")
    public Queue orderCreatedQueue() {
        return QueueBuilder.durable(QUEUE_ORDER_CREATED)
                .withArgument("x-dead-letter-exchange", EXCHANGE_ORDER_DLX)
                .withArgument("x-dead-letter-routing-key", ROUTING_KEY_ORDER_DLQ)
                .build();
    }

    @Bean
    public TopicExchange orderExchange() {
        return new TopicExchange(EXCHANGE_ORDER);
    }

    @Bean
    @ConditionalOnProperty(name = "payments.simulator.enabled", havingValue = "true")
    public Binding binding(Queue orderCreatedQueue, TopicExchange orderExchange) {
        return BindingBuilder
                .bind(orderCreatedQueue)
                .to(orderExchange)
                .with(ROUTING_KEY_ORDER_CREATED);
    }

    // --- Dead Letter Queue (DLQ) Bean Tanımları ---
    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(QUEUE_ORDER_DLQ).build();
    }

    @Bean
    public TopicExchange deadLetterExchange() {
        return new TopicExchange(EXCHANGE_ORDER_DLX);
    }

    @Bean
    public Binding deadLetterBinding(Queue deadLetterQueue, TopicExchange deadLetterExchange) {
        return BindingBuilder
                .bind(deadLetterQueue)
                .to(deadLetterExchange)
                .with(ROUTING_KEY_ORDER_DLQ);
    }

    // --- Payment Exchange & Kuyrukları ---
    @Bean
    public TopicExchange paymentExchange() {
        return new TopicExchange(EXCHANGE_PAYMENT);
    }

    @Bean
    public Queue paymentCompletedQueue() {
        return QueueBuilder.durable(QUEUE_PAYMENT_COMPLETED).build();
    }

    @Bean
    public Binding paymentCompletedBinding(Queue paymentCompletedQueue, TopicExchange paymentExchange) {
        return BindingBuilder
                .bind(paymentCompletedQueue)
                .to(paymentExchange)
                .with(ROUTING_KEY_PAYMENT_COMPLETED);
    }

    @Bean
    public Queue paymentFailedQueue() {
        return QueueBuilder.durable(QUEUE_PAYMENT_FAILED).build();
    }

    @Bean
    public Binding paymentFailedBinding(Queue paymentFailedQueue, TopicExchange paymentExchange) {
        return BindingBuilder
                .bind(paymentFailedQueue)
                .to(paymentExchange)
                .with(ROUTING_KEY_PAYMENT_FAILED);
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.findAndRegisterModules();
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(objectMapper);
        converter.setTypePrecedence(Jackson2JavaTypeMapper.TypePrecedence.INFERRED);
        return converter;
    }
}