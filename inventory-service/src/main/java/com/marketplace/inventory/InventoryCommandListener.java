package com.marketplace.inventory;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Takes the order saga's stock commands. Each command runs once per message id, in one transaction with
 * the stock change and the reply written to the outbox.
 */
@Component
class InventoryCommandListener {

    private static final Logger log = LoggerFactory.getLogger(InventoryCommandListener.class);

    // One try and three retries.
    private static final int MAX_RESERVE_ATTEMPTS = 4;

    record ReserveStock(UUID orderId, List<Line> lines) {
    }

    record Line(UUID productId, int quantity) {
    }

    record CommitStock(UUID orderId) {
    }

    record ReleaseStock(UUID orderId) {
    }

    record StockReserved(UUID orderId) {
    }

    record StockReservationFailed(UUID orderId, String reason, List<UUID> shortOf) {
    }

    private final IdempotentConsumer idempotentConsumer;
    private final ReservationService reservations;
    private final Outbox outbox;

    InventoryCommandListener(IdempotentConsumer idempotentConsumer, ReservationService reservations, Outbox outbox) {
        this.idempotentConsumer = idempotentConsumer;
        this.reservations = reservations;
        this.outbox = outbox;
    }

    @KafkaListener(topics = Topics.INVENTORY_COMMANDS, groupId = "inventory-service")
    void onCommand(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        switch (message.type()) {
            case "ReserveStock" -> reserve(message);
            case "CommitStock" -> {
                CommitStock command = idempotentConsumer.read(message, CommitStock.class);
                requireOrderId(command.orderId());
                idempotentConsumer.process(message, m -> reservations.commit(command.orderId()));
            }
            case "ReleaseStock" -> {
                ReleaseStock command = idempotentConsumer.read(message, ReleaseStock.class);
                requireOrderId(command.orderId());
                idempotentConsumer.process(message, m -> reservations.release(command.orderId()));
            }
            default -> log.debug("Ignoring {} {}", message.type(), message.id());
        }
    }

    private void reserve(InboundMessage message) {
        ReserveStock command = idempotentConsumer.read(message, ReserveStock.class);
        requireOrderId(command.orderId());
        if (command.lines() == null || command.lines().isEmpty()) {
            throw new InvalidMessageException("ReserveStock " + message.id() + " has no lines");
        }
        List<ReservationLine> lines = command.lines().stream().map(line -> {
            if (line == null || line.productId() == null || line.quantity() < 1) {
                throw new InvalidMessageException("ReserveStock " + message.id() + " has an invalid line");
            }
            return new ReservationLine(line.productId(), line.quantity());
        }).toList();

        // A lost race on a stock row rolls the whole attempt back, so each try is its own transaction. The
        // last loss propagates: it is a transient failure, which Kafka redelivers without limit and which
        // never cancels the order.
        for (int attempt = 1;; attempt++) {
            try {
                idempotentConsumer.process(message, m -> replyTo(command.orderId(), lines));
                return;
            } catch (OptimisticLockingFailureException ex) {
                if (attempt == MAX_RESERVE_ATTEMPTS) {
                    throw ex;
                }
                log.debug("Reserve for order {} lost a race (attempt {}), retrying", command.orderId(), attempt);
            }
        }
    }

    private void replyTo(UUID orderId, List<ReservationLine> lines) {
        switch (reservations.reserve(orderId, lines)) {
            case ReservationResult.Reserved reserved -> outbox.append(Topics.INVENTORY_EVENTS, orderId.toString(),
                    "StockReserved", new StockReserved(orderId));
            case ReservationResult.Insufficient insufficient -> outbox.append(Topics.INVENTORY_EVENTS,
                    orderId.toString(), "StockReservationFailed",
                    new StockReservationFailed(orderId, "OUT_OF_STOCK", insufficient.productIds()));
            case ReservationResult.Released released -> {
                // The order was cancelled meanwhile; nobody waits for an answer.
            }
        }
    }

    private static void requireOrderId(UUID orderId) {
        if (orderId == null) {
            throw new InvalidMessageException("Command has no orderId");
        }
    }
}
