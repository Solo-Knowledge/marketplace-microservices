package com.marketplace.notification;

import java.util.List;
import java.util.UUID;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;

/** Reads what the Mailpit container received, through its web API. */
class Mailpit {

    record Mail(String to, String subject) {
    }

    private final RestClient api;

    Mailpit(GenericContainer<?> container) {
        this.api = RestClient.create("http://" + container.getHost() + ":" + container.getMappedPort(8025));
    }

    void clear() {
        api.delete().uri("/api/v1/messages").retrieve().toBodilessEntity();
    }

    /** Mails whose text mentions the order id; every email ends with that id. */
    List<Mail> forOrder(UUID orderId) {
        var result = api.get().uri("/api/v1/search?query={q}", orderId.toString()).retrieve().body(Search.class);
        return result.messages().stream()
                .flatMap(message -> message.To().stream().map(to -> new Mail(to.Address(), message.Subject())))
                .toList();
    }

    int count(UUID orderId) {
        return forOrder(orderId).size();
    }

    record Search(List<Message> messages) {
    }

    record Message(String Subject, List<Address> To) {
    }

    record Address(String Address) {
    }
}
