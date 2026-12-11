package com.marketplace.notification;

import com.marketplace.common.messaging.ConsumerConfiguration;
import com.marketplace.common.messaging.Topics;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;

/** Reads order events and publishes nothing, so there is no outbox. */
@Configuration(proxyBeanMethods = false)
@Import(ConsumerConfiguration.class)
class MessagingConfig {

    @Bean
    KafkaAdmin.NewTopics consumedTopics() {
        return Topics.consumed(Topics.ORDER_EVENTS);
    }
}
