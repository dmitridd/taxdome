package com.taxdome.payments.exception;

import java.util.Collection;

/** The payer or one of the payees does not exist. Maps to 404. */
public class FirmNotFoundException extends RuntimeException {
    public FirmNotFoundException(Collection<String> missingUuids) {
        super("Firm(s) not found: " + String.join(", ", missingUuids));
    }
}
