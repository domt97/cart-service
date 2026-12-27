package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.cart.application.dto.FoundCheckout;
import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.application.event.PlaceCheckout;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartLine;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.Delivery;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomeReader;
import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.logging.MdcPropagation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private static final String SEND_DUE = sendSql("");
    /** The first time: only this one, whatever else is due. */
    private static final String SEND_THIS = sendSql("AND cart_id = ? AND cart_version = ?");

    private static String sendSql(String which) {
        return """
            WITH due AS MATERIALIZED (
                SELECT cart_id, cart_version FROM cart_checkouts
                WHERE status = 'PLACING' AND next_action_at <= now() AND %s %s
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
            RETURNING id, aggregate_id""".formatted(STILL_SENT, which, SAME, PlaceCheckout.TYPE, PlaceCheckout.TYPE, utc("now()"),
                utc("requested_at"));
    }

    private static String utc(String time) {
        return "to_char(" + time + " AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')";
    }

    private record Sent(UUID eventId, UUID cartId) {
    }

    /** A checkout as its customer sees it. */
    private static final String STATE = "cart_id, cart_version, status, checkout_id, orders, reasons";
    /** Exact amounts, and no error that quotes the text. */
    private static final ObjectMapper JSON = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build();

    private final JdbcTemplate jdbc;
    private final MdcPropagation mdcPropagation;

    @Override
    public void start(Cart cart, Delivery delivery, Map<StoreId, UUID> quotes) {
        UUID cartId = cart.getId().getValue();
        // GREATEST: now() is the start of this transaction, which may have waited.
        int locked = jdbc.update("UPDATE carts SET status = 'CHECKING_OUT', last_activity_at = GREATEST(last_activity_at, now()) "
                + "WHERE id = ? AND customer_id = ? AND version = ? AND status = 'ACTIVE'", cartId, cart.getCustomerId().getValue(), cart.getVersion());
        if (locked != 1) {
            throw new IllegalStateException("The cart was not locked by this transaction");
        }
        ObjectNode content = JsonNodeFactory.instance.objectNode();
        content.set("delivery", json(delivery));
        content.set("stores", stores(cart, quotes));
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, content, requested_at, next_action_at) "
                + "VALUES (?, ?, ?, 'PLACING', ?::jsonb, now(), now())", cartId, cart.getVersion(), cart.getCustomerId().getValue(), content.toString());
        if (send(SEND_THIS, cartId, cart.getVersion(), 1) != 1) {
            throw new IllegalStateException("The new checkout was not sent");
        }
    }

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
    public Optional<FoundCheckout> find(CheckoutKey key, Delivery delivery) {
        // Without content, once it is decided, nothing is compared.
        return jdbc.query("SELECT " + STATE + ", COALESCE(content -> 'delivery' <> ?::jsonb, false) AS other FROM cart_checkouts WHERE " + KEY,
                (row, n) -> new FoundCheckout(state(row), row.getBoolean("other")), json(delivery).toString(),
                key.cartId().getValue(), key.customerId().getValue(), key.cartVersion()).stream().findFirst();
    }

    @Override
    public Optional<CheckoutState> newest(CustomerId customerId) {
        return jdbc.query("SELECT " + STATE + " FROM (SELECT * FROM cart_checkouts WHERE customer_id = ? ORDER BY requested_at DESC LIMIT 1) newest "
                        + "WHERE status = 'PLACING' OR decided_at > now() - " + CartPersistenceAdapter.KEPT_AFTER_CLOSING,
                (row, n) -> state(row), customerId.getValue()).stream().findFirst();
    }

    @Override
    public int sendDue(int max) {
        return send(SEND_DUE, max);
    }

    /** @param args those of the statement; the correlation context, its last one, is added */
    private int send(String sql, Object... args) {
        ObjectNode correlation = JsonNodeFactory.instance.objectNode();
        mdcPropagation.capture().forEach(correlation::put);
        Object[] all = Arrays.copyOf(args, args.length + 1);
        all[args.length] = correlation.toString();
        List<Sent> sent = jdbc.query(sql, (row, n) -> new Sent(row.getObject("id", UUID.class), row.getObject("aggregate_id", UUID.class)), all);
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

    private static CheckoutState state(ResultSet row) throws SQLException {
        StoredCheckout.Status status = StoredCheckout.Status.valueOf(row.getString("status"));
        UUID checkoutId = row.getObject("checkout_id", UUID.class);
        CheckoutOutcome outcome = switch (status) {
            case PLACING -> null;
            case PLACED -> CheckoutOutcomeReader.placed(checkoutId, read(row.getString("orders"))).outcome();
            case REJECTED -> CheckoutOutcomeReader.rejected(checkoutId, read(row.getString("reasons"))).outcome();
        };
        return new CheckoutState(CartId.of(row.getObject("cart_id", UUID.class)), row.getLong("cart_version"), status, outcome);
    }

    private static JsonNode read(String json) {
        try {
            return JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The database returned unreadable JSON");
        }
    }

    /** As in PlaceCheckout (workspace contracts/events); what is absent is left out. */
    private static ObjectNode json(Delivery delivery) {
        ObjectNode json = JsonNodeFactory.instance.objectNode();
        Delivery.Address address = delivery.address();
        ObjectNode to = json.putObject("address").put("line1", address.line1());
        putIfThere(to, "line2", address.line2());
        putIfThere(to, "ward", address.ward());
        putIfThere(to, "district", address.district());
        to.put("city", address.city()).put("country", address.country());
        putIfThere(to, "postalCode", address.postalCode());
        return json.put("recipientName", delivery.recipientName()).put("phone", delivery.phone());
    }

    private static void putIfThere(ObjectNode json, String field, String text) {
        if (text != null) {
            json.put(field, text);
        }
    }

    /** One entry per store, without prices: order-service takes its own (BR-ORD-03). */
    private static ArrayNode stores(Cart cart, Map<StoreId, UUID> quotes) {
        ArrayNode stores = JsonNodeFactory.instance.arrayNode();
        Map<StoreId, ArrayNode> linesOf = new HashMap<>();
        for (CartLine line : cart.getLines()) {
            Item item = line.item();
            ObjectNode json = linesOf.computeIfAbsent(item.storeId(), store -> stores.addObject()
                            .put("merchantId", item.merchantId().getValue().toString()).put("storeId", store.getValue().toString())
                            .put("quoteId", quotes.get(store).toString()).putArray("lines"))
                    .addObject().put("lineId", line.id().toString()).put("productId", item.productId().getValue().toString())
                    .put("sku", item.sku().value()).put("quantity", line.quantity().value());
            if (line.note() != null) {
                json.put("note", line.note().value());
            }
        }
        return stores;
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
