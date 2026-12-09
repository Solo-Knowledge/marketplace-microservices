package com.marketplace.order;

import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import org.springframework.stereotype.Component;

/** Announces what happened to an order. Call inside the transaction that changed it. */
@Component
class OrderEvents {

    private final Outbox outbox;
    private final OrderRepository orders;

    OrderEvents(Outbox outbox, OrderRepository orders) {
        this.outbox = outbox;
        this.orders = orders;
    }

    void publish(Order order, String type) {
        // Flush so the generated id, timestamps and version are set before the snapshot is taken.
        orders.flush();
        outbox.append(Topics.ORDER_EVENTS, order.getId().toString(), type, OrderSnapshot.of(order));
    }
}
