package com.marketplace.catalog;

import static com.marketplace.catalog.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Races made deterministic: another transaction writes but does not commit, the request
 * blocks on that row lock, then the other transaction commits first.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ConcurrentWriteTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    DataSource dataSource;

    final UUID shopId = UUID.randomUUID();
    final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE products, shops");
        jdbcTemplate.update("INSERT INTO shops (id, name, slug, owner_id, created_at, updated_at) "
                + "VALUES (?, 'Shop', 'shop', 's1', now(), now())", shopId);
    }

    @Test
    void deleteProduct_alreadyBeingDeleted_returns409() throws Exception {
        insertProduct();

        var result = whileUncommitted("DELETE FROM products WHERE id = '" + productId + "'",
                () -> mvc.delete().with(seller("s1")).uri("/api/products/{id}", productId).exchange());

        assertProblem(result, HttpStatus.CONFLICT);
    }

    @Test
    void updateProduct_whileBeingDeleted_returns409() throws Exception {
        insertProduct();

        var result = whileUncommitted("DELETE FROM products WHERE id = '" + productId + "'",
                () -> mvc.put().with(seller("s1")).uri("/api/products/{id}", productId).contentType(APPLICATION_JSON)
                        .content("{\"name\":\"New\",\"price\":2.00}").exchange());

        assertProblem(result, HttpStatus.CONFLICT);
    }

    @Test
    void deleteShop_whileProductIsBeingAdded_returns409() throws Exception {
        var result = whileUncommitted(
                "INSERT INTO products VALUES ('%s', '%s', 'P', NULL, 1.00, now(), now())"
                        .formatted(productId, shopId),
                () -> mvc.delete().with(seller("s1")).uri("/api/shops/{id}", shopId).exchange());

        assertProblem(result, HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains("products");
    }

    @Test
    void createProduct_whileShopIsBeingDeleted_returns404() throws Exception {
        var result = whileUncommitted("DELETE FROM shops WHERE id = '" + shopId + "'",
                () -> mvc.post().with(seller("s1")).uri("/api/products").contentType(APPLICATION_JSON)
                        .content("{\"shopId\":\"%s\",\"name\":\"P\",\"price\":1.00}".formatted(shopId))
                        .exchange());

        assertProblem(result, HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Shop " + shopId + " not found");
    }

    private void insertProduct() {
        jdbcTemplate.update("INSERT INTO products VALUES (?, ?, 'P', NULL, 1.00, now(), now())",
                productId, shopId);
    }

    private MvcTestResult whileUncommitted(String sql, Supplier<MvcTestResult> request) throws Exception {
        try (Connection other = dataSource.getConnection(); Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            try {
                statement.execute(sql);
                var response = CompletableFuture.supplyAsync(request);
                awaitBlockedQuery(response);
                other.commit();
                return response.get(10, TimeUnit.SECONDS);
            } finally {
                rollbackAndRestore(other);
            }
        }
    }

    private static void rollbackAndRestore(Connection connection) throws SQLException {
        connection.rollback();
        connection.setAutoCommit(true);
    }

    private void awaitBlockedQuery(CompletableFuture<?> response) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (jdbcTemplate.queryForObject(
                "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'", Integer.class) == 0) {
            assertThat(response).as("request finished without waiting on the lock").isNotDone();
            assertThat(System.nanoTime()).as("request never blocked").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
