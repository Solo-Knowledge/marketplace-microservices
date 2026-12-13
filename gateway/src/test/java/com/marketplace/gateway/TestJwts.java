package com.marketplace.gateway;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Unsigned tokens: the gateway only reads {@code sub} from the payload and never checks the signature. */
final class TestJwts {

    private TestJwts() {
    }

    static String forSub(String sub) {
        return encode("{\"alg\":\"RS256\",\"typ\":\"JWT\"}") + "." + encode("{\"sub\":\"" + sub + "\"}") + ".x";
    }

    static String bearer(String sub) {
        return "Bearer " + forSub(sub);
    }

    static String encode(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
