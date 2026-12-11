package com.marketplace.notification;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

    /** Same tag as compose.yaml. */
    static final String MAILPIT_IMAGE = "axllent/mailpit:v1.27.10";

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18-alpine");
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer("apache/kafka:4.4.0");
    }

    /** A catch-all SMTP server (1025) with a web API (8025) to read what it received. */
    @Bean
    GenericContainer<?> mailpit() {
        return new GenericContainer<>(MAILPIT_IMAGE).withExposedPorts(1025, 8025);
    }

    @Bean
    DynamicPropertyRegistrar smtpProperties(GenericContainer<?> mailpit) {
        return registry -> {
            registry.add("spring.mail.host", mailpit::getHost);
            registry.add("spring.mail.port", () -> mailpit.getMappedPort(1025));
        };
    }
}
