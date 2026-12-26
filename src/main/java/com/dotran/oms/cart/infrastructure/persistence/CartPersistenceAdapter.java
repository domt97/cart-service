package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.ClosedCart;
import com.dotran.oms.cart.application.dto.OpenCart;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartChange;
import com.dotran.oms.cart.domain.model.CartLine;
import com.dotran.oms.cart.domain.model.CartStatus;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.ItemSnapshot;
import com.dotran.oms.cart.domain.model.Note;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Carts by plain SQL. The database's clock decides every time question, so instances never disagree. Hours, not
 * {@code '7 days'}: that would shift with a clock change of the session's time zone.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class CartPersistenceAdapter implements CartRepository {

    private static final String LIFETIME = "interval '168 hours'";
    static final String KEPT_AFTER_CLOSING = "interval '720 hours'";
    /** A cart the customer still has. One that is being ordered cannot change, and its 7 days do not count (ADR 0011). */
    private static final String OPEN = "c.status IN ('ACTIVE', 'CHECKING_OUT')";
    static final String ENDED = "status IN ('ABANDONED', 'CHECKED_OUT')";
    static final String OVERDUE = "(c.status = 'ACTIVE' AND c.last_activity_at <= now() - " + LIFETIME + ")";
    /** By the 7 days. An ordered cart is closed at another time (V2). */
    static final String CLOSED = "status = 'ABANDONED', closed_at = c.last_activity_at + " + LIFETIME;
    private static final String LINE_COLUMNS = "l.id AS line_id, l.merchant_id, l.store_id, l.product_id, l.sku, l.quantity, "
            + "l.store_name, l.product_name, l.sku_name, l.thumbnail_url, l.price, l.currency, l.note";
    private static final String LINE_ORDER = " ORDER BY l.added_at, l.id";

    private final JdbcTemplate jdbc;
    private final CartMetrics metrics;

    /**
     * The predicate stays {@code ACTIVE}: it is contained in the one of {@code uk_carts_open} too, so both unique indexes decide and none
     * of them raises an error. With the wider predicate, {@code uk_carts_live} would.
     */
    static final String INSERT_IF_NONE_LIVE = "INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) "
            + "VALUES (?, ?, 'ACTIVE', ?, now(), now()) ON CONFLICT (customer_id) WHERE status = 'ACTIVE' DO NOTHING";

    private record Head(CartId id, CartStatus status, long version, boolean overdue) {
    }

    @Override
    public CartSummary summary(CustomerId customerId) {
        return jdbc.query("SELECT c.id, c.version, COALESCE(SUM(l.quantity), 0) AS items, COUNT(l.id) AS lines "
                        + "FROM carts c LEFT JOIN cart_lines l ON l.cart_id = c.id WHERE c.customer_id = ? "
                        + "AND " + OPEN + " AND NOT " + OVERDUE + " GROUP BY c.id",
                (row, n) -> new CartSummary(customerId, CartId.of(uuid(row, "id")), row.getLong("version"), row.getInt("items"),
                        row.getInt("lines")), customerId.getValue())
                .stream().findFirst().orElseGet(() -> CartSummary.none(customerId));
    }

    @Override
    public Optional<Cart> findLive(CustomerId customerId) {
        return findOpen(customerId).filter(open -> !open.overdue()).map(OpenCart::cart);
    }

    @Override
    public Optional<OpenCart> findOpen(CustomerId customerId) {
        return jdbc.query("SELECT c.id, c.status, c.version, " + OVERDUE + " AS overdue, "
                + "(c.status = 'ACTIVE' AND c.last_activity_at <= now() - interval '1 hour') AS stale, " + LINE_COLUMNS
                + " FROM carts c LEFT JOIN cart_lines l ON l.cart_id = c.id WHERE c.customer_id = ? AND " + OPEN
                + LINE_ORDER, rows -> {
                    Head head = null;
                    boolean stale = false;
                    List<CartLine> lines = new ArrayList<>();
                    while (rows.next()) {
                        head = head(rows);
                        stale = rows.getBoolean("stale");
                        if (uuid(rows, "line_id") != null) {
                            lines.add(line(rows));
                        }
                    }
                    return head == null ? Optional.empty() : Optional.of(new OpenCart(
                            new Cart(head.id(), customerId, head.status(), head.version(), lines), head.overdue(), stale));
                }, customerId.getValue());
    }

    @Override
    public boolean closeIfOverdue(CartId cartId) {
        boolean closed = jdbc.update("UPDATE carts c SET " + CLOSED + " WHERE c.id = ? AND c.status = 'ACTIVE' AND " + OVERDUE,
                cartId.getValue()) == 1;
        if (closed) {
            metrics.closed(CartMetrics.ClosedBy.CALL, 1);
        }
        return closed;
    }

    @Override
    public boolean noteActivity(CartId cartId) {
        return jdbc.update("UPDATE carts c SET last_activity_at = GREATEST(last_activity_at, now()) "
                + "WHERE c.id = ? AND c.status = 'ACTIVE' AND NOT " + OVERDUE, cartId.getValue()) == 1;
    }

    @Override
    public Optional<ClosedCart> newestClosed(CustomerId customerId) {
        return jdbc.query("SELECT c.id, c.closed_at, (SELECT COALESCE(SUM(l.quantity), 0) FROM cart_lines l WHERE l.cart_id = c.id) "
                        + "AS items FROM (SELECT id, status, closed_at FROM carts WHERE customer_id = ? AND " + ENDED
                        + " ORDER BY closed_at DESC LIMIT 1) c WHERE c.status = 'ABANDONED' "
                        + "AND c.closed_at > now() - " + KEPT_AFTER_CLOSING,
                (row, n) -> new ClosedCart(CartId.of(uuid(row, "id")), row.getObject("closed_at", OffsetDateTime.class).toInstant(),
                        row.getInt("items")), customerId.getValue()).stream().filter(cart -> cart.itemCount() > 0).findFirst();
    }

    @Override
    public Optional<Cart> lockLive(CustomerId customerId) {
        Optional<Head> locked = jdbc.query("SELECT c.id, c.status, c.version, " + OVERDUE + " AS overdue "
                        + "FROM carts c WHERE c.customer_id = ? AND " + OPEN + " FOR UPDATE", (row, n) -> head(row),
                customerId.getValue()).stream().findFirst();
        if (locked.isPresent() && locked.get().overdue()) {
            closeIfOverdue(locked.get().id());
            return Optional.empty();
        }
        // A statement of its own, after the lock: it sees every line committed before.
        return locked.map(head -> new Cart(head.id(), customerId, head.status(), head.version(), jdbc.query("SELECT " + LINE_COLUMNS
                + " FROM cart_lines l WHERE l.cart_id = ?" + LINE_ORDER, (row, n) -> line(row), head.id().getValue())));
    }

    @Override
    public boolean insertIfNoneLive(Cart cart) {
        return jdbc.update(INSERT_IF_NONE_LIVE, cart.getId().getValue(), cart.getCustomerId().getValue(),
                cart.getVersion()) == 1;
    }

    @Override
    public void save(Cart cart, CartChange change) {
        UUID cartId = cart.getId().getValue();
        boolean written = write(cartId, change);
        // GREATEST: now() is the start of this transaction, which may have waited for a newer one.
        int carts = jdbc.update("UPDATE carts SET version = ?, last_activity_at = GREATEST(last_activity_at, now()) "
                + "WHERE id = ? AND status = 'ACTIVE' AND version = ?", cart.getVersion(), cartId, cart.getVersion() - 1);
        if (!written || carts != 1) {
            throw new IllegalStateException("The cart was not locked by this transaction");
        }
    }

    private boolean write(UUID cartId, CartChange change) {
        if (change instanceof CartChange.LineAdded added) {
            return insert(cartId, added.line()) == 1;
        }
        if (change instanceof CartChange.LineUpdated updated) {
            return update(cartId, updated.line()) == 1;
        }
        if (change instanceof CartChange.LineRemoved removed) {
            return jdbc.update("DELETE FROM cart_lines WHERE id = ? AND cart_id = ?", removed.lineId(), cartId) == 1;
        }
        return jdbc.update("DELETE FROM cart_lines WHERE cart_id = ?", cartId) > 0; // AllLinesRemoved
    }

    private int insert(UUID cartId, CartLine line) {
        Item item = line.item();
        ItemSnapshot shown = line.snapshot();
        // Without the note: a new line never has one (Cart.add).
        // clock_timestamp(): adds that waited for each other keep the order in which they got the cart.
        return jdbc.update("INSERT INTO cart_lines (id, cart_id, merchant_id, store_id, product_id, sku, quantity, store_name, "
                        + "product_name, sku_name, thumbnail_url, price, currency, added_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, clock_timestamp(), clock_timestamp())",
                line.id(), cartId, item.merchantId().getValue(), item.storeId().getValue(), item.productId().getValue(),
                item.sku().value(), line.quantity().value(), shown.storeName(), shown.productName(), shown.skuName(),
                shown.thumbnailUrl(), shown.price(), shown.currency());
    }

    private int update(UUID cartId, CartLine line) {
        ItemSnapshot shown = line.snapshot();
        return jdbc.update("UPDATE cart_lines SET merchant_id = ?, product_id = ?, quantity = ?, store_name = ?, product_name = ?, "
                        + "sku_name = ?, thumbnail_url = ?, price = ?, currency = ?, note = ?, updated_at = clock_timestamp() "
                        + "WHERE id = ? AND cart_id = ?",
                line.item().merchantId().getValue(), line.item().productId().getValue(), line.quantity().value(),
                shown.storeName(), shown.productName(), shown.skuName(), shown.thumbnailUrl(), shown.price(), shown.currency(),
                line.note() == null ? null : line.note().value(), line.id(), cartId);
    }

    private static Head head(ResultSet row) throws SQLException {
        return new Head(CartId.of(uuid(row, "id")), CartStatus.valueOf(row.getString("status")), row.getLong("version"), row.getBoolean("overdue"));
    }

    private static CartLine line(ResultSet row) throws SQLException {
        String note = row.getString("note");
        return new CartLine(uuid(row, "line_id"),
                new Item(MerchantId.of(uuid(row, "merchant_id")), StoreId.of(uuid(row, "store_id")),
                        ProductId.of(uuid(row, "product_id")), new SkuCode(row.getString("sku"))),
                new Quantity(row.getInt("quantity")),
                new ItemSnapshot(row.getString("store_name"), row.getString("product_name"), row.getString("sku_name"),
                        row.getString("thumbnail_url"), row.getBigDecimal("price"), row.getString("currency")),
                note == null ? null : new Note(note));
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }
}
