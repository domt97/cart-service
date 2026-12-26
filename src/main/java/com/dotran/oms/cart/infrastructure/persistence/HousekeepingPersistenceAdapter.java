package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.repository.HousekeepingRepository;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.annotation.PersistenceAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.dotran.oms.cart.infrastructure.persistence.CartPersistenceAdapter.CLOSED;
import static com.dotran.oms.cart.infrastructure.persistence.CartPersistenceAdapter.ENDED;
import static com.dotran.oms.cart.infrastructure.persistence.CartPersistenceAdapter.KEPT_AFTER_CLOSING;
import static com.dotran.oms.cart.infrastructure.persistence.CartPersistenceAdapter.OVERDUE;

/**
 * Each statement picks its rows with {@code FOR UPDATE SKIP LOCKED}: several instances share the work, a cart in use is left
 * for the next run, and a row that changed before it was locked is checked again.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class HousekeepingPersistenceAdapter implements HousekeepingRepository {

    private final JdbcTemplate jdbc;
    private final CartMetrics metrics;

    @Override
    public int closeOverdueCarts(int max) {
        int closed = jdbc.update("WITH due AS MATERIALIZED (SELECT c.id FROM carts c WHERE c.status = 'ACTIVE' AND " + OVERDUE
                + " ORDER BY c.last_activity_at LIMIT ? FOR UPDATE SKIP LOCKED) "
                + "UPDATE carts c SET " + CLOSED + " FROM due WHERE c.id = due.id", max);
        metrics.closed(CartMetrics.ClosedBy.JOB, closed);
        return closed;
    }

    @Override
    public int deleteClosedCarts(int max) {
        return jdbc.update("WITH due AS MATERIALIZED (SELECT id FROM carts WHERE " + ENDED + " AND closed_at <= now() - "
                + KEPT_AFTER_CLOSING + " ORDER BY closed_at LIMIT ? FOR UPDATE SKIP LOCKED) "
                + "DELETE FROM carts c USING due WHERE c.id = due.id", max);
    }

    @Override
    public int deleteAddKeys(int max) {
        return jdbc.update("WITH due AS MATERIALIZED (SELECT customer_id, idempotency_key FROM cart_add_keys "
                + "WHERE created_at <= now() - interval '24 hours' ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED) "
                + "DELETE FROM cart_add_keys k USING due WHERE k.customer_id = due.customer_id "
                + "AND k.idempotency_key = due.idempotency_key", max);
    }

    /** Locks only the checkout, never its cart: it cannot wait in a circle with an outcome or with the deletion of the cart. */
    @Override
    public int deleteDecidedCheckouts(int max) {
        return jdbc.update("WITH due AS MATERIALIZED (SELECT cart_id, cart_version FROM cart_checkouts WHERE status <> 'PLACING' "
                + "AND decided_at <= now() - " + KEPT_AFTER_CLOSING + " ORDER BY decided_at LIMIT ? FOR UPDATE SKIP LOCKED) "
                + "DELETE FROM cart_checkouts k USING due WHERE k.cart_id = due.cart_id AND k.cart_version = due.cart_version", max);
    }

    @Override
    public double oldestOverdueSeconds() {
        Double seconds = jdbc.queryForObject("SELECT EXTRACT(EPOCH FROM now() - interval '168 hours' - min(last_activity_at)) "
                + "FROM carts WHERE status = 'ACTIVE'", Double.class);
        return seconds == null ? 0 : Math.max(0, seconds);
    }
}
