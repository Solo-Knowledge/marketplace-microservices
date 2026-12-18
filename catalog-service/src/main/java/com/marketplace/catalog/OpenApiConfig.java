package com.marketplace.catalog;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The document is read through the gateway's Swagger UI, so its server is relative to that host. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    @Bean
    OpenAPI catalogOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Marketplace catalog").version("phase-5c"))
                .addServersItem(new Server().url("/").description("Through the gateway"));
    }
}
