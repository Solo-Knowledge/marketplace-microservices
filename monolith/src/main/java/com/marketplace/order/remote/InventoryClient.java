package com.marketplace.order.remote;

import com.marketplace.order.remote.RemoteDtos.ReserveRequest;
import com.marketplace.order.remote.RemoteDtos.ReserveResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** The inventory service's internal reservation API, as the order module uses it. */
@HttpExchange("/internal/reservations")
interface InventoryClient {

    @PostExchange
    ReserveResponse reserve(@RequestBody ReserveRequest request);

    @PostExchange("/{orderId}/commit")
    void commit(@PathVariable UUID orderId);

    @PostExchange("/{orderId}/release")
    void release(@PathVariable UUID orderId);
}
