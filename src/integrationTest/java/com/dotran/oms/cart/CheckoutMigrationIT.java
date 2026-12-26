package com.dotran.oms.cart;

import com.dotran.oms.cart.support.PostgresIT;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** V2 on a database that is in use: the rows stay, and an instance of the version before goes on working. */
@DisplayName("Migration V2 on existing carts")
class CheckoutMigrationIT extends PostgresIT {

    private static final String SCHEMA = "cart_before_v2";
    private static final String CARTS = "SELECT id, customer_id, status, version, last_activity_at, created_at, closed_at FROM carts ORDER BY id";
    private static final String LINES = "SELECT id, cart_id, sku, quantity, price, added_at FROM cart_lines ORDER BY id";
    // As V1's code writes them.
    private static final String NEW_CART = "INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) "
            + "VALUES (?, ?, 'ACTIVE', 0, now(), now()) ON CONFLICT (customer_id) WHERE status = 'ACTIVE' DO NOTHING";
    private static final String NEW_LINE = "INSERT INTO cart_lines (id, cart_id, merchant_id, store_id, product_id, sku, quantity, "
            + "store_name, product_name, sku_name, thumbnail_url, price, currency, added_at, updated_at) VALUES (gen_random_uuid(), ?, "
            + "gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'TEA', 2, 'S', 'P', null, null, 1, 'VND', now(), now())";
    private static final String CLOSE = "UPDATE carts SET status = 'ABANDONED', closed_at = last_activity_at + interval '168 hours' "
            + "WHERE customer_id = ? AND status = 'ACTIVE'";

    private final JdbcTemplate old = new JdbcTemplate(schema(SCHEMA));

    private void migrateTo(String version) {
        Flyway.configure().dataSource(schema(SCHEMA)).schemas(SCHEMA).locations("classpath:db/migration").target(version).load()
                .migrate();
    }

    @Test
    @DisplayName("nothing is lost or changed, and the statements of the version before still work")
    void rollingDeploy() {
        migrateTo("1");
        UUID lan = UUID.randomUUID();
        UUID minh = UUID.randomUUID();
        for (UUID customer : List.of(lan, minh)) {
            UUID cart = UUID.randomUUID();
            assertThat(old.update(NEW_CART, cart, customer)).isEqualTo(1);
            old.update(NEW_LINE, cart);
        }
        old.update(CLOSE, minh);
        String before = old.queryForList(CARTS) + "" + old.queryForList(LINES);

        migrateTo("2");
        assertThat(old.queryForList(CARTS) + "" + old.queryForList(LINES)).isEqualTo(before);
        assertThat(old.queryForObject("SELECT count(*) FROM cart_lines WHERE note IS NULL", Integer.class)).isEqualTo(2);

        assertThat(old.update(NEW_CART, UUID.randomUUID(), lan)).as("lan has a live cart").isZero();
        UUID next = UUID.randomUUID();
        assertThat(old.update(NEW_CART, next, minh)).isEqualTo(1);
        assertThat(old.update(NEW_LINE, next)).isEqualTo(1);
        assertThat(old.update(CLOSE, minh)).isEqualTo(1);
        assertThat(old.update("DELETE FROM carts WHERE status = 'ABANDONED'")).isEqualTo(2);
        assertThat(old.queryForObject("SELECT count(*) FROM cart_lines", Integer.class)).isEqualTo(1);
    }
}
