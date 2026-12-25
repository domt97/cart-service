package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartChange;
import com.dotran.oms.cart.domain.model.CartLine;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.ItemSnapshot;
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
    private static final String LIVE = "c.customer_id = ? AND c.status = 'ACTIVE' AND c.last_activity_at > now() - " + LIFETIME;
    private static final String LINE_COLUMNS = "l.id AS line_id, l.merchant_id, l.store_id, l.product_id, l.sku, l.quantity, "
            + "l.store_name, l.product_name, l.sku_name, l.thumbnail_url, l.price, l.currency";
    private static final String LINE_ORDER = " ORDER BY l.added_at, l.id";

    private final JdbcTemplate jdbc;
    private final CartMetrics metrics;

    private record Head(CartId id, long version, boolean overdue) {
    }

    @Override
    public CartSummary summary(CustomerId customerId) {
        return jdbc.query("SELECT c.id, c.version, COALESCE(SUM(l.quantity), 0) AS items, COUNT(l.id) AS lines "
                        + "FROM carts c LEFT JOIN cart_lines l ON l.cart_id = c.id WHERE " + LIVE + " GROUP BY c.id",
                (row, n) -> new CartSummary(customerId, CartId.of(uuid(row, "id")), row.getLong("version"), row.getInt("items"),
                        row.getInt("lines")), customerId.getValue())
                .stream().findFirst().orElseGet(() -> CartSummary.none(customerId));
    }

    @Override
    public Optional<Cart> findLive(CustomerId customerId) {
        return jdbc.query("SELECT c.id, c.version, " + LINE_COLUMNS + " FROM carts c LEFT JOIN cart_lines l ON l.cart_id = c.id "
                + "WHERE " + LIVE + LINE_ORDER, rows -> {
                    CartId id = null;
                    long version = 0;
                    List<CartLine> lines = new ArrayList<>();
                    while (rows.next()) {
                        id = CartId.of(uuid(rows, "id"));
                        version = rows.getLong("version");
                        if (uuid(rows, "line_id") != null) {
                            lines.add(line(rows));
                        }
                    }
                    return Optional.ofNullable(id == null ? null : new Cart(id, customerId, version, lines));
                }, customerId.getValue());
    }

    @Override
    public Optional<Cart> lockLive(CustomerId customerId) {
        Optional<Head> locked = jdbc.query("SELECT id, version, last_activity_at <= now() - " + LIFETIME + " AS overdue "
                        + "FROM carts WHERE customer_id = ? AND status = 'ACTIVE' FOR UPDATE",
                (row, n) -> new Head(CartId.of(uuid(row, "id")), row.getLong("version"), row.getBoolean("overdue")),
                customerId.getValue()).stream().findFirst();
        if (locked.isPresent() && locked.get().overdue()) {
            jdbc.update("UPDATE carts SET status = 'ABANDONED', closed_at = last_activity_at + " + LIFETIME + " WHERE id = ?",
                    locked.get().id().getValue());
            metrics.closed(CartMetrics.ClosedBy.CALL);
            return Optional.empty();
        }
        // A statement of its own, after the lock: it sees every line committed before.
        return locked.map(head -> new Cart(head.id(), customerId, head.version(), jdbc.query("SELECT " + LINE_COLUMNS
                + " FROM cart_lines l WHERE l.cart_id = ?" + LINE_ORDER, (row, n) -> line(row), head.id().getValue())));
    }

    @Override
    public boolean insertIfNoneLive(Cart cart) {
        return jdbc.update("INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) "
                        + "VALUES (?, ?, 'ACTIVE', ?, now(), now()) ON CONFLICT (customer_id) WHERE status = 'ACTIVE' DO NOTHING",
                cart.getId().getValue(), cart.getCustomerId().getValue(), cart.getVersion()) == 1;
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
                        + "sku_name = ?, thumbnail_url = ?, price = ?, currency = ?, updated_at = clock_timestamp() "
                        + "WHERE id = ? AND cart_id = ?",
                line.item().merchantId().getValue(), line.item().productId().getValue(), line.quantity().value(),
                shown.storeName(), shown.productName(), shown.skuName(), shown.thumbnailUrl(), shown.price(), shown.currency(),
                line.id(), cartId);
    }

    private static CartLine line(ResultSet row) throws SQLException {
        return new CartLine(uuid(row, "line_id"),
                new Item(MerchantId.of(uuid(row, "merchant_id")), StoreId.of(uuid(row, "store_id")),
                        ProductId.of(uuid(row, "product_id")), new SkuCode(row.getString("sku"))),
                new Quantity(row.getInt("quantity")),
                new ItemSnapshot(row.getString("store_name"), row.getString("product_name"), row.getString("sku_name"),
                        row.getString("thumbnail_url"), row.getBigDecimal("price"), row.getString("currency")));
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }
}
