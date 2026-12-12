package com.marketplace.notification;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Topics;
import com.marketplace.common.messaging.TransientFailureException;
import com.marketplace.notification.Emails.Draft;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * Emails the buyer and the seller about order events. The email is sent inside the transaction that marks the
 * message processed: a failed send rolls the mark back and the message is retried. A crash after the send and
 * before the commit can send an email twice (ADR-005).
 */
@Component
class OrderEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    private final IdempotentConsumer idempotentConsumer;
    private final Recipients recipients;
    private final JavaMailSender mailSender;
    private final String from;

    OrderEventListener(IdempotentConsumer idempotentConsumer, Recipients recipients, JavaMailSender mailSender,
                       @Value("${marketplace.notification.from}") String from) {
        this.idempotentConsumer = idempotentConsumer;
        this.recipients = recipients;
        this.mailSender = mailSender;
        this.from = from;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "notification-service")
    void onEvent(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        if (!Emails.sendsFor(message.type())) {
            log.debug("Ignoring {} {}", message.type(), message.id());
            return;
        }
        OrderEvent event = idempotentConsumer.read(message, OrderEvent.class);
        if (event.orderId() == null || event.buyerId() == null) {
            throw new InvalidMessageException(message.type() + " " + message.id() + " has no orderId or buyerId");
        }
        idempotentConsumer.process(message, m -> {
            // Resolve every address before the first send, so a failed lookup does not resend an earlier email.
            Map<Draft, String> addresses = new LinkedHashMap<>();
            for (Draft draft : Emails.forEvent(message.type(), event)) {
                String userId = switch (draft.who()) {
                    case BUYER -> event.buyerId();
                    case SELLER -> event.sellerId();
                };
                Optional<String> address = userId == null ? Optional.empty() : recipients.emailOf(userId);
                if (address.isEmpty()) {
                    log.warn("No email for the {} of order {}, skipping '{}'", draft.who(), event.orderId(),
                            draft.subject());
                    continue;
                }
                addresses.put(draft, address.get());
            }
            addresses.forEach((draft, to) -> send(to, draft));
        });
    }

    private void send(String to, Draft draft) {
        try {
            MimeMessage mime = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, "UTF-8");
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(draft.subject());
            helper.setText(draft.body(), false);
            mailSender.send(mime);
        } catch (MailException | MessagingException e) {
            throw new TransientFailureException("Cannot send '" + draft.subject() + "' to " + to, e);
        }
    }
}
