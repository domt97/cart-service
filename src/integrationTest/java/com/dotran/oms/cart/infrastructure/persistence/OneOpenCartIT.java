package com.dotran.oms.cart.infrastructure.persistence;

import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.core.domain.id.CustomerId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** What the races cannot show for sure, because they rarely hit the moment between Postgres's look and its insert. */
@DisplayName("A customer's first cart under two unique indexes")
class OneOpenCartIT extends PostgresIT {

    @Autowired
    private CartRepository carts;

    @Test
    @DisplayName("both indexes decide without an error, so two first adds at once never end in one")
    void bothIndexesDecide() {
        List<String> plan = jdbc.queryForList("EXPLAIN " + CartPersistenceAdapter.INSERT_IF_NONE_LIVE, String.class,
                UUID.randomUUID(), UUID.randomUUID(), 0);
        assertThat(plan).filteredOn(line -> line.contains("Conflict Arbiter Indexes")).singleElement().asString()
                .contains("uk_carts_live", "uk_carts_open");
    }

    @Test
    @DisplayName("no second cart next to one that is being ordered; a new one after the order")
    void nextToOrderedCart() {
        CustomerId lan = CustomerId.newCustomerId();
        assertThat(carts.insertIfNoneLive(Cart.empty(lan))).isTrue();
        assertThat(carts.insertIfNoneLive(Cart.empty(lan))).isFalse();
        jdbc.update("UPDATE carts SET status = 'CHECKING_OUT'");
        assertThat(carts.insertIfNoneLive(Cart.empty(lan))).isFalse();
        jdbc.update("UPDATE carts SET status = 'CHECKED_OUT', closed_at = now()");
        assertThat(carts.insertIfNoneLive(Cart.empty(lan))).isTrue();
    }
}
