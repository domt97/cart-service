package com.dotran.oms.cart.application.event;

import lombok.experimental.UtilityClass;

/**
 * The command that asks order-service to place a checkout (ADR 0007; workspace contracts/events). Only its name is here: the payload is
 * put together in the database ({@code CheckoutPersistenceAdapter}), so the address does not pass through this service again.
 */
@UtilityClass
public class PlaceCheckout {

    /** Topic and event type. */
    public static final String TYPE = "PlaceCheckout";
}
