package com.marketplace.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.Scheduled;

/** The poll interval can be set with the documented {@code OUTBOX_POLL_INTERVAL} variable (spec 7.11). */
class OutboxPollIntervalTests {

    @Test
    void outboxPollIntervalVariable_setsTheInterval() throws Exception {
        assertThat(resolve(new MockEnvironment().withProperty("OUTBOX_POLL_INTERVAL", "2s"))).isEqualTo("2s");
    }

    @Test
    void property_winsOverTheVariable() throws Exception {
        var env = new MockEnvironment()
                .withProperty("OUTBOX_POLL_INTERVAL", "2s")
                .withProperty("marketplace.outbox.poll-interval", "1h");

        assertThat(resolve(env)).isEqualTo("1h");
    }

    @Test
    void nothingSet_defaultsTo200ms() throws Exception {
        assertThat(resolve(new MockEnvironment())).isEqualTo("200ms");
    }

    private static String resolve(MockEnvironment env) throws Exception {
        String expression = OutboxPublisher.class.getMethod("publishBatch").getAnnotation(Scheduled.class)
                .fixedDelayString();
        return env.resolveRequiredPlaceholders(expression);
    }
}
