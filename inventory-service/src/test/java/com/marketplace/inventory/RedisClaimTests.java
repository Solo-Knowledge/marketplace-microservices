package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.inventory.flash-sale.claim-strategy=redis"})
@AutoConfigureMockMvc
class RedisClaimTests extends ClaimStrategyContract {

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    @Autowired
    MockMvcTester mvc;

    @Test
    void strategy_isRedis() {
        assertThat(strategy).isInstanceOf(RedisClaimStrategy.class);
    }

    @Test
    void counterLost_isRebuiltWithoutOverselling() {
        FlashSale sale = openSale(10);
        for (String buyer : new String[] {"a", "b", "c"}) {
            assertThat(claim(sale, buyer)).isEqualTo(ClaimOutcome.CLAIMED);
        }

        redis.delete("inventory:flash-sale:" + sale.getId() + ":counter");

        assertThat(claim(sale, "d")).isEqualTo(ClaimOutcome.CLAIMED);
        assertThat(counter(sale)).isEqualTo(6);
    }

    @Test
    void claim_redisDown_is503() {
        FlashSale sale = openSale(10);
        var docker = redisContainer.getDockerClient();
        docker.pauseContainerCmd(redisContainer.getContainerId()).exec();
        try {
            var result = mvc.post().uri("/internal/flash-sales/{id}/claims", sale.getId())
                    .with(jwt().jwt(token -> token.subject("service-account"))
                            .authorities(new SimpleGrantedAuthority("ROLE_SERVICE")))
                    .contentType(APPLICATION_JSON).content("{\"buyerId\":\"a\"}").exchange();

            assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
                    .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
            assertThat(result).bodyJson().extractingPath("$.detail")
                    .isEqualTo("The flash sale is unavailable, try again");
        } finally {
            docker.unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }
    }
}
