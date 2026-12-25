package com.dotran.oms.cart;

import com.dotran.oms.cart.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Tables of the cart (V1)")
class CartTablesIT extends PostgresIT {

    private UUID cart(UUID customer, String status, long version, boolean closed) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at, closed_at) "
                + "VALUES (?, ?, ?, ?, now(), now(), CASE WHEN ? THEN now() END)", id, customer, status, version, closed);
        return id;
    }

    private void line(UUID cart, UUID store, String sku, int quantity, String price) {
        jdbc.update("INSERT INTO cart_lines (id, cart_id, merchant_id, store_id, product_id, sku, quantity, store_name, "
                        + "product_name, price, currency, added_at, updated_at) VALUES (gen_random_uuid(), ?, gen_random_uuid(), "
                        + "?, gen_random_uuid(), ?, ?, 'Shop', 'Pho', ?, 'VND', now(), now())",
                cart, store, sku, quantity, new BigDecimal(price));
    }

    private static void refusedBy(String constraint, Runnable write) {
        assertThatThrownBy(write::run).isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining(constraint);
    }

    @Test
    @DisplayName("the migration created the schema in an empty database")
    void migrated() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart.flyway_schema_history WHERE version = '1' AND success",
                Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("one live cart per customer, next to any number of closed ones")
    void oneLiveCart() {
        UUID lan = UUID.randomUUID();
        cart(lan, "ABANDONED", 3, true);
        cart(lan, "ABANDONED", 1, true);
        cart(lan, "ACTIVE", 0, false);
        refusedBy("uk_carts_live", () -> cart(lan, "ACTIVE", 0, false));
        assertThatCode(() -> cart(UUID.randomUUID(), "ACTIVE", 0, false)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an unknown status, a negative version, and a closing time that does not fit the status")
    void cartChecks() {
        UUID lan = UUID.randomUUID();
        refusedBy("ck_carts_status", () -> cart(lan, "CHECKED_OUT", 0, false));
        refusedBy("ck_carts_version", () -> cart(lan, "ACTIVE", -1, false));
        refusedBy("ck_carts_closed", () -> cart(lan, "ACTIVE", 0, true));
        refusedBy("ck_carts_closed", () -> cart(lan, "ABANDONED", 0, false));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 100, -1})
    @DisplayName("a quantity outside 1..99")
    void quantity(int quantity) {
        UUID id = cart(UUID.randomUUID(), "ACTIVE", 0, false);
        refusedBy("ck_cart_lines_quantity", () -> line(id, UUID.randomUUID(), "A", quantity, "1"));
    }

    @ParameterizedTest
    @CsvSource({"1,0", "99,9999999999999999.99"})
    @DisplayName("the smallest and largest quantity and price fit")
    void limitsFit(int quantity, String price) {
        UUID id = cart(UUID.randomUUID(), "ACTIVE", 0, false);
        assertThatCode(() -> line(id, UUID.randomUUID(), "\uD83D\uDE00".repeat(100), quantity, price)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("one line per store and code; the code is compared exactly; a negative price is refused")
    void lines() {
        UUID id = cart(UUID.randomUUID(), "ACTIVE", 0, false);
        UUID store = UUID.randomUUID();
        line(id, store, "A1", 1, "1");
        refusedBy("uk_cart_lines_item", () -> line(id, store, "A1", 1, "1"));
        assertThatCode(() -> line(id, store, "a1", 1, "1")).doesNotThrowAnyException();
        assertThatCode(() -> line(id, UUID.randomUUID(), "A1", 1, "1")).doesNotThrowAnyException();
        refusedBy("ck_cart_lines_price", () -> line(id, store, "B", 1, "-0.01"));
        refusedBy("fk_cart_lines_cart", () -> line(UUID.randomUUID(), store, "A1", 1, "1"));
    }

    @Test
    @DisplayName("deleting a cart deletes its lines, and only those")
    void cascade() {
        UUID gone = cart(UUID.randomUUID(), "ABANDONED", 1, true);
        UUID stays = cart(UUID.randomUUID(), "ACTIVE", 1, false);
        line(gone, UUID.randomUUID(), "A", 1, "1");
        line(stays, UUID.randomUUID(), "A", 1, "1");
        jdbc.update("DELETE FROM carts WHERE id = ?", gone);
        assertThat(jdbc.queryForList("SELECT cart_id FROM cart_lines", UUID.class)).containsExactly(stays);
    }

    @Test
    @DisplayName("an add key counts per customer")
    void addKeys() {
        String insert = "INSERT INTO cart_add_keys VALUES (?, ?, gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'A', 1, now())";
        UUID key = UUID.randomUUID();
        UUID lan = UUID.randomUUID();
        jdbc.update(insert, lan, key);
        refusedBy("pk_cart_add_keys", () -> jdbc.update(insert, lan, key));
        assertThatCode(() -> jdbc.update(insert, UUID.randomUUID(), key)).doesNotThrowAnyException();
    }
}
