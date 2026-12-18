package com.marketplace.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CatalogSchemaTests {

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void schema_hasOnlyTheCatalogTables() {
        assertThat(jdbcTemplate.queryForList("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'", String.class))
                .containsExactlyInAnyOrder("shops", "products");
    }
}
