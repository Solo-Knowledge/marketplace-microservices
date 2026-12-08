package com.marketplace.order.remote;

import com.marketplace.order.remote.RemoteDtos.ChargeRequest;
import com.marketplace.order.remote.RemoteDtos.ChargeResponse;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

/** The payment service's internal API, as the order module uses it. */
interface PaymentClient {

    @PostExchange("/internal/payments")
    ChargeResponse charge(@RequestBody ChargeRequest request);
}
