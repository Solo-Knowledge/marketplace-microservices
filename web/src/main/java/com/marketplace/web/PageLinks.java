package com.marketplace.web;

import java.util.Map;
import java.util.TreeMap;
import org.springframework.web.util.UriComponentsBuilder;

/** Links for the pagination fragment: a path with the page's other query parameters kept. */
public final class PageLinks {

    private PageLinks() {
    }

    /**
     * The start of a page link, ready for {@code page=N} to be appended: {@code /products?shopId=…&}.
     * Parameters with an empty value are left out.
     */
    public static String prefix(String path, Map<String, ?> params) {
        var builder = UriComponentsBuilder.fromPath(path);
        new TreeMap<>(params).forEach((name, value) -> {
            if (value != null && !value.toString().isEmpty()) {
                builder.queryParam(name, value);
            }
        });
        String uri = builder.encode().build().toUriString();
        return uri + (uri.contains("?") ? "&" : "?");
    }
}
