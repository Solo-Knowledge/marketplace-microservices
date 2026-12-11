package com.marketplace.common.messaging;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.kafka.core.KafkaAdmin;

/** Topic names and their declarations. Infrastructure only, no business payloads. */
public final class Topics {

    public static final String INVENTORY_COMMANDS = "inventory-commands";
    public static final String INVENTORY_EVENTS = "inventory-events";
    public static final String PAYMENT_COMMANDS = "payment-commands";
    public static final String PAYMENT_EVENTS = "payment-events";
    public static final String ORDER_EVENTS = "order-events";
    public static final String SHIPPING_EVENTS = "shipping-events";

    private static final int PARTITIONS = 3;
    private static final short REPLICAS = 1;
    private static final Map<String, String> KEEP_FOREVER = Map.of("retention.ms", "-1");

    private Topics() {
    }

    /** Topics a service writes to: 3 partitions, replication factor 1; {@code order-events} is kept forever. */
    public static KafkaAdmin.NewTopics published(String... names) {
        return new KafkaAdmin.NewTopics(topics(names, false));
    }

    /** Topics a service reads: the same as {@link #published}, plus a {@code <name>-dlt} dead-letter topic each. */
    public static KafkaAdmin.NewTopics consumed(String... names) {
        return new KafkaAdmin.NewTopics(topics(names, true));
    }

    private static NewTopic[] topics(String[] names, boolean withDeadLetter) {
        List<NewTopic> result = new ArrayList<>();
        for (String name : names) {
            NewTopic topic = new NewTopic(name, PARTITIONS, REPLICAS);
            if (ORDER_EVENTS.equals(name)) {
                topic.configs(KEEP_FOREVER);
            }
            result.add(topic);
            if (withDeadLetter) {
                result.add(new NewTopic(name + "-dlt", PARTITIONS, REPLICAS).configs(KEEP_FOREVER));
            }
        }
        return result.toArray(NewTopic[]::new);
    }
}
