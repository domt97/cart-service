package com.dotran.oms.cart.domain.exception;

import lombok.Getter;

import java.util.List;

/** Values a customer may not send. Each text says the rule, never the value. */
@Getter
public class InvalidFieldException extends RuntimeException {

    private final transient List<String> rules;

    public InvalidFieldException(String rule) {
        this(List.of(rule));
    }

    public InvalidFieldException(List<String> rules) {
        super(String.join("; ", rules));
        this.rules = List.copyOf(rules);
    }
}
