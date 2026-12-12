package com.marketplace.cart;

class CatalogUnavailableException extends RuntimeException {

    CatalogUnavailableException(Throwable cause) {
        super("The catalog could not be reached", cause);
    }
}
