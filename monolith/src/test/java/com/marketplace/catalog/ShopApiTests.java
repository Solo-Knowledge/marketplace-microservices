package com.marketplace.catalog;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.jayway.jsonpath.JsonPath;
import com.marketplace.TestcontainersConfiguration;
import java.io.UnsupportedEncodingException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ShopApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE shops CASCADE");
    }

    @Test
    void createShop_returns201WithLocationAndBody() {
        var result = post("{\"name\":\"Shop A\",\"slug\":\"shop-a\"}");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result.getResponse().getHeader("Location")).matches(".*/api/shops/[0-9a-f-]{36}");
        assertThat(result).bodyJson().extractingPath("$.slug").isEqualTo("shop-a");
    }

    @Test
    void createShop_withDuplicateSlug_returns409() {
        createShop("Shop A", "shop-a");

        var result = post("{\"name\":\"Other\",\"slug\":\"shop-a\"}");

        assertProblem(result, HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.title").isEqualTo("Conflict");
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains("shop-a");
    }

    @Test
    void createShop_withInvalidBody_returns400WithFieldErrors() {
        var result = post("{\"name\":\"\",\"slug\":\"Bad Slug\"}");

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors[*].field").asArray()
                .containsExactlyInAnyOrder("name", "slug");
    }

    @Test
    void createShop_withMalformedJson_returns400() {
        assertProblem(post("{"), HttpStatus.BAD_REQUEST);
    }

    @Test
    void getShop_unknownId_returns404() {
        var id = UUID.randomUUID();

        var result = mvc.get().uri("/api/shops/{id}", id).exchange();

        assertProblem(result, HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.title").isEqualTo("Not Found");
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Shop " + id + " not found");
    }

    @Test
    void getShop_withNonUuidId_returns400() {
        assertProblem(mvc.get().uri("/api/shops/abc").exchange(), HttpStatus.BAD_REQUEST);
    }

    @Test
    void updateShop_changesNameKeepsSlug() throws UnsupportedEncodingException {
        var created = post("{\"name\":\"Shop A\",\"slug\":\"shop-a\"}").getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");
        Instant createdUpdatedAt = Instant.parse(JsonPath.read(created, "$.updatedAt"));

        var result = mvc.put().with(seller("s1")).uri("/api/shops/{id}", id).contentType(APPLICATION_JSON)
                .content("{\"name\":\"New\"}").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.name").isEqualTo("New");
        assertThat(result).bodyJson().extractingPath("$.slug").isEqualTo("shop-a");
        String updatedAt = JsonPath.read(result.getResponse().getContentAsString(), "$.updatedAt");
        assertThat(Instant.parse(updatedAt)).isAfter(createdUpdatedAt);
    }

    @Test
    void listShops_isPagedAndSortedByName() {
        createShop("C", "shop-c");
        createShop("A", "shop-a");
        createShop("B", "shop-b");

        var result = mvc.get().uri("/api/shops?size=2&sort=name,asc").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content.length()").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.content[0].name").isEqualTo("A");
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$.totalPages").isEqualTo(2);
    }

    @Test
    void listShops_withUnknownSortProperty_returns400() {
        var result = mvc.get().uri("/api/shops?sort=foo").exchange();

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Unknown sort property: foo");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-name", "name desc", "class", "name)", "LENGTH(name)"})
    void listShops_withMalformedSort_returns400(String sort) {
        assertProblem(mvc.get().uri("/api/shops").param("sort", sort).exchange(), HttpStatus.BAD_REQUEST);
    }

    @Test
    void listShops_withOversizedPage_isCappedAt100() {
        var result = mvc.get().uri("/api/shops?size=100000").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.size").isEqualTo(100);
    }

    @Test
    void deleteShop_returns204_thenGetReturns404() {
        var id = createShop("Shop A", "shop-a");

        assertThat(mvc.delete().with(seller("s1")).uri("/api/shops/{id}", id)).hasStatus(HttpStatus.NO_CONTENT);
        assertProblem(mvc.get().uri("/api/shops/{id}", id).exchange(), HttpStatus.NOT_FOUND);
    }

    @Test
    void createShop_setsOwnerFromToken() {
        var result = post("{\"name\":\"Shop A\",\"slug\":\"shop-a\"}");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).bodyJson().extractingPath("$.ownerId").isEqualTo("s1");
    }

    @Test
    void renameShop_ofAnotherSeller_returns403() {
        var id = createShop("Shop A", "shop-a");

        var result = mvc.put().with(seller("s2")).uri("/api/shops/{id}", id).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Hijacked\"}").exchange();

        assertProblem(result, HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/shops/{id}", id)).bodyJson().extractingPath("$.name").isEqualTo("Shop A");
    }

    @Test
    void deleteShop_ofAnotherSeller_returns403() {
        var id = createShop("Shop A", "shop-a");

        var result = mvc.delete().with(seller("s2")).uri("/api/shops/{id}", id).exchange();

        assertProblem(result, HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/shops/{id}", id)).hasStatusOk();
    }

    @Test
    void sellerShops_returnsOnlyShopsOwnedByCaller() {
        createShopAs("seller-a", "A1", "a-one");
        createShopAs("seller-a", "A2", "a-two");
        createShopAs("seller-b", "B1", "b-one");

        var result = mvc.get().uri("/api/seller/shops").with(seller("seller-a")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[*].slug").asArray()
                .containsExactlyInAnyOrder("a-one", "a-two");
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(2);
    }

    @Test
    void sellerShops_asBuyer_returns403() {
        assertProblem(mvc.get().uri("/api/seller/shops").with(buyer("buyer-1")).exchange(), HttpStatus.FORBIDDEN);
    }

    @Test
    void sellerShops_withUnknownSortField_returns400() {
        assertProblem(mvc.get().uri("/api/seller/shops?sort=ownerId").with(seller("seller-a")).exchange(),
                HttpStatus.BAD_REQUEST);
    }

    private MvcTestResult post(String body) {
        return postAs("s1", body);
    }

    private MvcTestResult postAs(String sub, String body) {
        return mvc.post().with(seller(sub)).uri("/api/shops").contentType(APPLICATION_JSON).content(body).exchange();
    }

    private String createShop(String name, String slug) {
        return createShopAs("s1", name, slug);
    }

    private String createShopAs(String sub, String name, String slug) {
        var result = postAs(sub, "{\"name\":\"%s\",\"slug\":\"%s\"}".formatted(name, slug));
        assertThat(result).hasStatus(HttpStatus.CREATED);
        var location = result.getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
