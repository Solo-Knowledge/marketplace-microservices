package com.marketplace.wallet;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** The same merchantTxnId was sent again with a different buyer or amount. */
public class DebitConflictException extends ResponseStatusException {

    public DebitConflictException(String merchantTxnId) {
        super(HttpStatus.CONFLICT, "merchantTxnId " + merchantTxnId + " was already used for another buyer or amount");
    }
}
