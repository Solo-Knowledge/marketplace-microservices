package com.marketplace.common.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Configuration;

@AutoConfigureTracing
@SpringBootTest(classes = TraceContextsTests.App.class, properties = "spring.sql.init.mode=never")
class TraceContextsTests {

    static final String STORED = "{\"traceparent\":\"00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\"}";
    static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, KafkaAutoConfiguration.class})
    @Import(TracingConfiguration.class)
    static class App {
    }

    @Autowired TraceContexts traces;

    @Test
    void current_withoutASpan_isNull() {
        assertThat(traces.current()).isNull();
    }

    @Test
    void continueIn_runsTheWorkInTheStoredTrace() {
        AtomicReference<String> inside = new AtomicReference<>();
        traces.continueIn(STORED, "work", () -> inside.set(traces.current()));

        assertThat(inside.get()).contains(TRACE_ID).doesNotContain("b7ad6b7169203331");
        assertThat(traces.current()).isNull();
    }

    @Test
    void continueIn_workThrows_rethrowsTheSameException() {
        IllegalStateException thrown = new IllegalStateException("boom");

        assertThatThrownBy(() -> traces.continueIn(STORED, "work", () -> {
            throw thrown;
        })).isSameAs(thrown);
    }

    @Test
    void continuing_insideTheSameTrace_returnsTheCurrentContext() {
        AtomicReference<String> result = new AtomicReference<>();
        traces.continueIn(STORED, "work", () -> result.set(traces.continuing(STORED)));

        assertThat(result.get()).contains(TRACE_ID).isNotEqualTo(STORED);
    }

    @Test
    void continuing_insideAnotherTrace_returnsTheStoredContext() {
        String other = "{\"traceparent\":\"00-11111111111111111111111111111111-2222222222222222-01\"}";
        AtomicReference<String> result = new AtomicReference<>();
        traces.continueIn(other, "work", () -> result.set(traces.continuing(STORED)));

        assertThat(result.get()).isEqualTo(STORED);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "not json", "{}", "{\"traceparent\":\"x\"}", "{\"traceparent\":5}",
            "{\"traceparent\":\"a-b-c-d\"}"})
    void unreadableContext_runsTheWorkUntraced(String stored) {
        AtomicInteger runs = new AtomicInteger();

        assertThatCode(() -> traces.continueIn(stored, "work", runs::incrementAndGet)).doesNotThrowAnyException();

        assertThat(runs.get()).isEqualTo(1);
    }
}
