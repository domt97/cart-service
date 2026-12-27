package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.application.event.PlaceCheckout;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.logging.MdcPropagation;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Checkouts by plain SQL; the database's clock. {@code orders} and {@code reasons} have the shape of order-service's messages. */
@Slf4j
@PersistenceAdapter
@RequiredArgsConstructor
public class CheckoutPersistenceAdapter implements CheckoutRepository {

    private static final String BEING_ORDERED = " WHERE id = ? AND customer_id = ? AND version = ? AND status = 'CHECKING_OUT'";
    private static final String KEY = "cart_id = ? AND customer_id = ? AND cart_version = ?";

    private static final String SAME = "k.cart_id = due.cart_id AND k.cart_version = due.cart_version";
    /** From this age on nothing is sent any more: order-service is asked. Its reserve window (10 minutes, ADR 0007) is over then. */
    private static final String STILL_SENT = "requested_at > now() - interval '11 minutes'";

    /**
     * Everything in the database, in one statement: the address leaves it only through the outbox, and every send says the same, also in a
     * field that this version does not know. The next time is the first mark after now, so marks missed while the service was down
     * are left out and not made up for in a burst. The times are written in UTC with a Z, whatever the session's time zone is.
     */
    private static final String SEND = """
            WITH due AS MATERIALIZED (
                SELECT cart_id, cart_version FROM cart_checkouts
                WHERE status = 'PLACING' AND next_action_at <= now() AND %s
                ORDER BY next_action_at LIMIT ? FOR UPDATE SKIP LOCKED
            ), sent AS (
                UPDATE cart_checkouts k SET attempts = attempts + 1, next_action_at = (
                    SELECT min(k.requested_at + mark * interval '1 minute') FROM unnest(ARRAY[1, 2, 4, 11]) AS mark
                    WHERE k.requested_at + mark * interval '1 minute' > now())
                FROM due WHERE %s
                RETURNING gen_random_uuid() AS event_id, k.customer_id, k.cart_id, k.cart_version, k.requested_at, k.content
            )
            INSERT INTO outbox_events (id, customer_id, aggregate_type, aggregate_id, event_type, payload, correlation_context, created_at)
            SELECT event_id, customer_id, 'Checkout', cart_id, '%s', content || jsonb_build_object(
                    'eventId', event_id, 'eventType', '%s', 'occurredAt', %s, 'customerId', customer_id,
                    'cartId', cart_id, 'cartVersion', cart_version, 'requestedAt', %s), ?::jsonb, now()
            FROM sent
            RETURNING id, aggregate_id""".formatted(STILL_SENT, SAME, PlaceCheckout.TYPE, PlaceCheckout.TYPE, utc("now()"), utc("requested_at"));

    private static String utc(String time) {
        return "to_char(" + time + " AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')";
    }

    private record Sent(UUID eventId, UUID cartId) {
    }

    private final JdbcTemplate jdbc;
    private final MdcPropagation mdcPropagation;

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

    @Override
    public int sendDue(int max) {
        ObjectNode correlation = JsonNodeFactory.instance.objectNode();
        mdcPropagation.capture().forEach(correlation::put);
        List<Sent> sent = jdbc.query(SEND, (row, n) -> new Sent(row.getObject("id", UUID.class), row.getObject("aggregate_id", UUID.class)),
                max, correlation.toString());
        if (sent.isEmpty()) {
            return 0;
        }
        // In the same transaction: Debezium reads the inserts from the log, and the table stays empty.
        int deleted = jdbc.update("DELETE FROM outbox_events WHERE id = ANY (?)", (Object) sent.stream().map(Sent::eventId).toArray(UUID[]::new));
        if (deleted != sent.size()) {
            throw new IllegalStateException("Outbox delete removed " + deleted + " of " + sent.size() + " rows");
        }
        // "Queued", not "published": the records exist only once the transaction commits.
        sent.forEach(one -> log.info("Outbox message queued: eventType={} eventId={} key={}", PlaceCheckout.TYPE, one.eventId(), one.cartId()));
        return sent.size();
    }

    @Override
    public Optional<CheckoutKey> takeNextToAsk() {
        return jdbc.query("WITH due AS MATERIALIZED (SELECT cart_id, cart_version FROM cart_checkouts WHERE status = 'PLACING' "
                        + "AND next_action_at <= now() AND NOT " + STILL_SENT + " ORDER BY next_action_at LIMIT 1 FOR UPDATE SKIP LOCKED) "
                        + "UPDATE cart_checkouts k SET next_action_at = now() + CASE WHEN requested_at > now() - interval '15 minutes' "
                        + "THEN interval '1 minute' ELSE interval '5 minutes' END FROM due WHERE " + SAME
                        + " RETURNING k.customer_id, k.cart_id, k.cart_version",
                (row, n) -> new CheckoutKey(CustomerId.of(row.getObject("customer_id", UUID.class)),
                        CartId.of(row.getObject("cart_id", UUID.class)), row.getLong("cart_version"))).stream().findFirst();
    }

    @Override
    public double oldestOpenSeconds() {
        Double seconds = jdbc.queryForObject("SELECT EXTRACT(EPOCH FROM now() - LEAST("
                + "(SELECT min(requested_at) FROM cart_checkouts WHERE status = 'PLACING'), "
                + "(SELECT min(c.last_activity_at) FROM carts c WHERE c.status = 'CHECKING_OUT' AND NOT EXISTS (SELECT 1 FROM cart_checkouts k "
                + "WHERE k.cart_id = c.id AND k.cart_version = c.version AND k.status = 'PLACING'))))", Double.class);
        return seconds == null ? 0 : Math.max(0, seconds);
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
