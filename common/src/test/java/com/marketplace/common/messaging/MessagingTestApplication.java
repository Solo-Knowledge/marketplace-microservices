package com.marketplace.common.messaging;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import(OutboxConfiguration.class)
class MessagingTestApplication {
}
