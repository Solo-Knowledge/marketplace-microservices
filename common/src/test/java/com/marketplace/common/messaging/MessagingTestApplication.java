package com.marketplace.common.messaging;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

@SpringBootApplication
@Import({OutboxConfiguration.class, ConsumerConfiguration.class})
class MessagingTestApplication {

    @Bean
    KafkaAdmin.NewTopics testTopics() {
        return Topics.consumed("test-events");
    }

    /**
     * Test listener on {@code test-events}. Everything is keyed by message id, so records that other tests
     * publish to the same topic cannot disturb a test: they run the default behaviour (do nothing).
     */
    @Component
    static class TestEventsListener {

        private final IdempotentConsumer consumer;
        private final Map<UUID, AtomicInteger> deliveries = new ConcurrentHashMap<>();
        private final Map<UUID, AtomicInteger> failures = new ConcurrentHashMap<>();
        private final Map<UUID, AtomicInteger> worked = new ConcurrentHashMap<>();
        private final Map<UUID, Consumer<InboundMessage>> behaviours = new ConcurrentHashMap<>();

        TestEventsListener(IdempotentConsumer consumer) {
            this.consumer = consumer;
        }

        @KafkaListener(topics = "test-events", groupId = "consumer-tests")
        void on(ConsumerRecord<String, String> record) {
            InboundMessage message = InboundMessage.from(record);
            count(deliveries, message.id());
            try {
                consumer.process(message, m -> {
                    count(worked, m.id());
                    Consumer<InboundMessage> behaviour = behaviours.get(m.id());
                    if (behaviour != null) {
                        behaviour.accept(m);
                    }
                });
            } catch (RuntimeException e) {
                count(failures, message.id());
                throw e;
            }
        }

        /** What the work does for this message id; the default is nothing. */
        void behave(UUID id, Consumer<InboundMessage> behaviour) {
            behaviours.put(id, behaviour);
        }

        int deliveries(UUID id) {
            return get(deliveries, id);
        }

        int failures(UUID id) {
            return get(failures, id);
        }

        int workRuns(UUID id) {
            return get(worked, id);
        }

        /** Same as the work for a payload that must be parsed: uses {@link IdempotentConsumer#read}. */
        <T> Consumer<InboundMessage> reading(Class<T> type) {
            return m -> consumer.read(m, type);
        }

        private static void count(Map<UUID, AtomicInteger> map, UUID id) {
            map.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
        }

        private static int get(Map<UUID, AtomicInteger> map, UUID id) {
            AtomicInteger n = map.get(id);
            return n == null ? 0 : n.get();
        }
    }
}
