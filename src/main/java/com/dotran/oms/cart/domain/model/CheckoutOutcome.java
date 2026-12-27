package com.dotran.oms.cart.domain.model;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** How a checkout ended, as order-service decided it. It is final: nothing changes it later (ADR 0007). */
public sealed interface CheckoutOutcome {

    /** order-service's own id of the checkout. */
    UUID checkoutId();

    /** Every order of the checkout, one per store. */
    record Placed(UUID checkoutId, List<PlacedOrder> orders) implements CheckoutOutcome {

        /** One order per store (BR-ORD-05), and a cart holds 10 stores. */
        public static final int MAX_ORDERS = 10;

        public Placed {
            Objects.requireNonNull(checkoutId);
            orders = List.copyOf(orders);
            if (orders.isEmpty() || orders.size() > MAX_ORDERS) {
                throw new IllegalArgumentException("A placed checkout has 1 to 10 orders");
            }
        }
    }

    /** Nothing was ordered. The reasons only explain it: a refusal without any that can be read is still a refusal. */
    record Rejected(UUID checkoutId, List<RejectionReason> reasons) implements CheckoutOutcome {

        public Rejected {
            Objects.requireNonNull(checkoutId);
            reasons = List.copyOf(reasons);
        }
    }
}
