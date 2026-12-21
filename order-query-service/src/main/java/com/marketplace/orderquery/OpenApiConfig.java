package com.marketplace.orderquery;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The document is read through the gateway's Swagger UI, so its server is relative to that host. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    @Bean
    OpenAPI orderQueryOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Order query service").version("phase-7"))
                .addServersItem(new Server().url("/").description("Through the gateway"));
    }
}
