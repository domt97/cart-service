package com.dotran.oms.cart.infrastructure.security;

import io.swagger.v3.oas.annotations.Parameter;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The signed-in customer, a {@code CustomerId} from the token's {@code sub}. Always the <b>first</b> parameter of a
 * handler: arguments are resolved in order, so a token whose {@code sub} is not a UUID is 403 before the body is read.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Parameter(hidden = true)
public @interface CurrentCustomer {
}
