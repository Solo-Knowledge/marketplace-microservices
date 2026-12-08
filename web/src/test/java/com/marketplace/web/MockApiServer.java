package com.marketplace.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.restclient.test.autoconfigure.AutoConfigureMockRestServiceServer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

/**
 * Page tests: the whole web app with MockMvc, and the marketplace API replaced by a
 * {@link org.springframework.test.web.client.MockRestServiceServer} bound to the
 * {@code RestClient.Builder} the API client is built from. Inject the server with
 * {@code @Autowired MockRestServiceServer api}; it is reset after each test. API bodies come
 * from {@link ApiJson}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMockRestServiceServer
public @interface MockApiServer {

    String API = "http://localhost:8080";
}
