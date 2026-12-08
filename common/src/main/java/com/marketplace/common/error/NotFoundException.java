package com.marketplace.common.error;

import java.util.UUID;

public class NotFoundException extends RuntimeException {

    public NotFoundException(String resource, UUID id) {
        super("%s %s not found".formatted(resource, id));
    }
}
