package com.marketplace.payment;

import com.marketplace.common.messaging.ConsumerConfiguration;
import com.marketplace.common.messaging.OutboxConfiguration;
import com.marketplace.common.messaging.Topics;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;

@Configuration(proxyBeanMethods = false)
@Import({OutboxConfiguration.class, ConsumerConfiguration.class})
class MessagingConfig {

    @Bean
    KafkaAdmin.NewTopics publishedTopics() {
        return Topics.published(Topics.PAYMENT_EVENTS);
    }

    @Bean
    KafkaAdmin.NewTopics consumedTopics() {
        return Topics.consumed(Topics.PAYMENT_COMMANDS);
    }
}
