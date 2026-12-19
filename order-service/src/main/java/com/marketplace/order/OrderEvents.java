package com.marketplace.order;

import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import com.marketplace.common.tracing.TraceContexts;
import org.springframework.stereotype.Component;

/** Announces what happened to an order. Call inside the transaction that changed it. */
@Component
class OrderEvents {

    private final Outbox outbox;
    private final OrderRepository orders;
    private final TraceContexts traces;
    private final OrderMetrics metrics;

    OrderEvents(Outbox outbox, OrderRepository orders, TraceContexts traces, OrderMetrics metrics) {
        this.outbox = outbox;
        this.orders = orders;
        this.traces = traces;
        this.metrics = metrics;
    }

    void publish(Order order, String type) {
        // Flush so the generated id, timestamps and version are set before the snapshot is taken.
        orders.flush();
        outbox.append(Topics.ORDER_EVENTS, order.getId().toString(), type, OrderSnapshot.of(order),
                traces.continuing(order.getTraceContext()));
        // Paying and confirming are requests with traces of their own; this tag finds them from the order.
        traces.tagCurrent("order.id", order.getId().toString());
        metrics.published(order, type);
    }
}
