package com.ecommerce.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "outbox.relay.fixed-delay-ms=600000"
})
class EcommerceCoreApiApplicationTests extends AbstractIntegrationTest {

    @Test
    void contextLoads() {
    }
}