package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Checkouts by plain SQL; the database's clock. {@code orders} and {@code reasons} have the shape of order-service's messages. */
@PersistenceAdapter
@RequiredArgsConstructor
public class CheckoutPersistenceAdapter implements CheckoutRepository {

    private static final String BEING_ORDERED = " WHERE id = ? AND customer_id = ? AND version = ? AND status = 'CHECKING_OUT'";
    private static final String KEY = "cart_id = ? AND customer_id = ? AND cart_version = ?";

    private final JdbcTemplate jdbc;

    @Override
    public boolean closeOrdered(CheckoutKey key) {
        return change("UPDATE carts SET status = 'CHECKED_OUT', closed_at = now()" + BEING_ORDERED, key);
    }

    @Override
    public boolean reopen(CheckoutKey key) {
        // GREATEST: now() is the start of this transaction, which may have waited.
        return change("UPDATE carts SET status = 'ACTIVE', version = version + 1, "
                + "last_activity_at = GREATEST(last_activity_at, now())" + BEING_ORDERED, key);
    }

    private boolean change(String sql, CheckoutKey key) {
        return jdbc.update(sql, key.cartId().getValue(), key.customerId().getValue(), key.cartVersion()) == 1;
    }

    @Override
    public boolean decide(CheckoutKey key, CheckoutOutcome outcome) {
        String orders = outcome instanceof CheckoutOutcome.Placed placed ? orders(placed.orders()) : null;
        String reasons = outcome instanceof CheckoutOutcome.Rejected rejected ? reasons(rejected.reasons()) : null;
        return jdbc.update("UPDATE cart_checkouts SET status = ?, checkout_id = ?, orders = ?::jsonb, reasons = ?::jsonb, "
                        + "decided_at = now(), content = NULL, next_action_at = NULL WHERE " + KEY + " AND status = 'PLACING'",
                (orders == null ? StoredCheckout.Status.REJECTED : StoredCheckout.Status.PLACED).name(), outcome.checkoutId(),
                orders, reasons, key.cartId().getValue(), key.customerId().getValue(), key.cartVersion()) == 1;
    }

    @Override
    public Optional<StoredCheckout> find(CheckoutKey key) {
        return jdbc.query("SELECT status, checkout_id FROM cart_checkouts WHERE " + KEY,
                (row, n) -> new StoredCheckout(StoredCheckout.Status.valueOf(row.getString("status")),
                        row.getObject("checkout_id", UUID.class)),
                key.cartId().getValue(), key.customerId().getValue(), key.cartVersion()).stream().findFirst();
    }

    private static String orders(List<PlacedOrder> orders) {
        ArrayNode json = JsonNodeFactory.instance.arrayNode();
        orders.forEach(order -> json.addObject().put("orderId", order.orderId().getValue().toString())
                .put("merchantId", order.merchantId().getValue().toString())
                .put("storeId", order.storeId().getValue().toString()).put("orderNumber", order.orderNumber()));
        return json.toString();
    }

    private static String reasons(List<RejectionReason> reasons) {
        ArrayNode json = JsonNodeFactory.instance.arrayNode();
        for (RejectionReason reason : reasons) {
            ObjectNode one = json.addObject().put("code", reason.code());
            if (reason.storeId() != null) {
                one.put("storeId", reason.storeId().getValue().toString());
            }
            if (reason.sku() != null) {
                one.put("sku", reason.sku().value());
            }
            if (reason.deliveryFee() != null) {
                one.putObject("deliveryFee").put("amount", reason.deliveryFee().amount())
                        .put("currency", reason.deliveryFee().currency());
            }
        }
        return json.toString();
    }
}
