package com.taxdome.payments;

import java.math.BigDecimal;

final class Money {

    private Money() {
    }

    /** 12550 -> "125.50" */
    static String format(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }
}
