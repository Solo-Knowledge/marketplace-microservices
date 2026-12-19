package com.marketplace.common.tracing;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class TracingConfiguration {

    /**
     * The no-op fallbacks are for apps without a tracer. {@code @SpringBootTest} only stops the export; a {@code Tracer}
     * still exists, but it records spans only with {@code @AutoConfigureTracing}.
     */
    @Bean
    public TraceContexts traceContexts(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator,
                                       JsonMapper jsonMapper) {
        return new TraceContexts(tracer.getIfAvailable(() -> Tracer.NOOP),
                propagator.getIfAvailable(() -> Propagator.NOOP), jsonMapper);
    }
}
