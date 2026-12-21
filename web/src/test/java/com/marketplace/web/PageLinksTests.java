package com.marketplace.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriComponentsBuilder;

class PageLinksTests {

    @Test
    void reservedCharactersInAFilter_surviveThePageLink() {
        String original = "50% + quà & {thẻ}";

        String link = PageLinks.prefix("/x", Map.of("q", original)) + "page=1";

        assertThat(link).contains("%2B", "%26", "%25");
        var params = UriComponentsBuilder.fromUriString(link).build().getQueryParams();
        assertThat(java.net.URLDecoder.decode(params.getFirst("q"), java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo(original);
        assertThat(params.getFirst("page")).isEqualTo("1");
    }

    @Test
    void emptyValues_areLeftOut() {
        assertThat(PageLinks.prefix("/x", Map.of("q", ""))).isEqualTo("/x?");
    }
}
