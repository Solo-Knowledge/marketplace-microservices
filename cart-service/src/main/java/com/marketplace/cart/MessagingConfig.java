package com.marketplace.cart;

import com.marketplace.common.messaging.KafkaErrorHandling;
import com.marketplace.common.messaging.Topics;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;

/** Kafka for a service without a database: error handling and dead-lettering, but no outbox or processed log. */
@Configuration(proxyBeanMethods = false)
@Import(KafkaErrorHandling.class)
class MessagingConfig {

    @Bean
    KafkaAdmin.NewTopics consumedTopics() {
        return Topics.consumed(Topics.ORDER_EVENTS);
    }
}
