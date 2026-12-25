package com.dotran.oms.cart.infrastructure.rest.exception;

import lombok.Getter;

import java.util.List;

/** A request with wrong values (400): one sentence for each, none repeating a value. */
@Getter
public class InvalidRequestException extends RuntimeException {

    private final transient List<String> errors;

    public InvalidRequestException(List<String> errors) {
        super("Invalid request");
        this.errors = List.copyOf(errors);
    }
}
