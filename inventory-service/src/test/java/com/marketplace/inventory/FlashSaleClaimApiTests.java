package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FlashSaleClaimApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    FlashSaleRepository saleRepository;

    FlashSales sales;

    @BeforeEach
    void setUp() {
        sales = new FlashSales(jdbc, saleRepository);
    }

    @Test
    void claim_asService_returnsTerms() {
        UUID productId = sales.stockedProduct(20);
        FlashSale sale = sales.openSale(productId, 10);

        var result = claim(sale.getId(), service(), "{\"buyerId\":\"b1\"}");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.flashSaleId").isEqualTo(sale.getId().toString());
        assertThat(result).bodyJson().extractingPath("$.productId").isEqualTo(productId.toString());
        assertThat(result).bodyJson().extractingPath("$.price").isEqualTo(29.0);
    }

    @Test
    void claim_soldOut_is409WithCode() {
        FlashSale sale = sales.openSale(sales.stockedProduct(5), 1);
        assertThat(claim(sale.getId(), service(), "{\"buyerId\":\"b1\"}")).hasStatusOk();

        var result = claim(sale.getId(), service(), "{\"buyerId\":\"b2\"}");

        assertProblem(result, HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("SOLD_OUT");
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("The flash sale is sold out");
    }

    @Test
    void claim_unknownSale_is404() {
        assertProblem(claim(UUID.randomUUID(), service(), "{\"buyerId\":\"b1\"}"), HttpStatus.NOT_FOUND);
    }

    @Test
    void claim_asUser_is403() {
        FlashSale sale = sales.openSale(sales.stockedProduct(5), 1);

        var result = claim(sale.getId(),
                jwt().jwt(token -> token.subject("b1")).authorities(new SimpleGrantedAuthority("ROLE_BUYER")),
                "{\"buyerId\":\"b1\"}");

        assertProblem(result, HttpStatus.FORBIDDEN);
    }

    @Test
    void claim_blankBuyer_is400() {
        FlashSale sale = sales.openSale(sales.stockedProduct(5), 1);

        assertProblem(claim(sale.getId(), service(), "{\"buyerId\":\" \"}"), HttpStatus.BAD_REQUEST);
    }

    @Test
    void release_asService_is204_andTheSlotComesBack() {
        FlashSale sale = sales.openSale(sales.stockedProduct(5), 1);
        assertThat(claim(sale.getId(), service(), "{\"buyerId\":\"b1\"}")).hasStatusOk();

        assertThat(release(sale.getId(), service(), "b1")).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(claim(sale.getId(), service(), "{\"buyerId\":\"b2\"}")).hasStatusOk();
    }

    @Test
    void release_withoutAClaim_is204() {
        FlashSale sale = sales.openSale(sales.stockedProduct(5), 1);

        assertThat(release(sale.getId(), service(), "nobody")).hasStatus(HttpStatus.NO_CONTENT);
    }

    @Test
    void release_asUser_is403() {
        FlashSale sale = sales.openSale(sales.stockedProduct(5), 1);

        var result = release(sale.getId(),
                jwt().jwt(token -> token.subject("b1")).authorities(new SimpleGrantedAuthority("ROLE_BUYER")), "b1");

        assertProblem(result, HttpStatus.FORBIDDEN);
    }

    private MvcTestResult release(UUID saleId, RequestPostProcessor caller, String buyerId) {
        return mvc.delete().uri("/internal/flash-sales/{id}/claims/{buyer}", saleId, buyerId).with(caller).exchange();
    }

    private MvcTestResult claim(UUID saleId, RequestPostProcessor caller, String body) {
        return mvc.post().uri("/internal/flash-sales/{id}/claims", saleId).with(caller)
                .contentType(APPLICATION_JSON).content(body).exchange();
    }

    private static RequestPostProcessor service() {
        return jwt().jwt(token -> token.subject("service-account"))
                .authorities(new SimpleGrantedAuthority("ROLE_SERVICE"));
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
