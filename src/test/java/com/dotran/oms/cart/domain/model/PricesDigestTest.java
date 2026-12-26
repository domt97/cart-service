package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.model.StoreFacts.SkuFacts;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.dotran.oms.cart.support.TestItems.item;
import static com.dotran.oms.cart.support.TestItems.priced;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("The digest of the prices a page showed (BR-CRT-08)")
class PricesDigestTest {

    private final StoreId store = StoreId.newStoreId();
    private final CartId id = CartId.newCartId();
    private final CartLine tea = line("TEA", 2);
    private final CartLine milk = line("MILK", 1);
    private final Map<String, SkuFacts> skus = new HashMap<>();
    private final Map<StoreId, Map<String, StockFacts>> stock = new HashMap<>();

    PricesDigestTest() {
        sells(tea, "120000", "VND", "ACTIVE");
        sells(milk, "30000", "VND", "ACTIVE");
    }

    private CartLine line(String sku, int quantity) {
        return new CartLine(UUID.randomUUID(), item(store, sku), new Quantity(quantity), priced("1"), null);
    }

    private void sells(CartLine line, String price, String currency, String status) {
        skus.put(line.item().sku().value(), new SkuFacts(true, line.item().productId().getValue(), "Name", null, null,
                price == null ? null : new BigDecimal(price), currency, status, "ACTIVE"));
    }

    private String digest(CartId cart, long version, CartLine... lines) {
        StoreFacts facts = new StoreFacts(true, "Shop", "ACTIVE", "VND", true, List.of(), skus);
        return PricesDigest.of(new Cart(cart, CustomerId.newCustomerId(), CartStatus.ACTIVE, version, List.of(lines)),
                CartPage.of(List.of(lines), new CartFacts(Map.of(store, facts), stock)));
    }

    @Test
    @DisplayName("the same for the same page: not the order of the lines, 120000.00, a name or the stock change it")
    void same() {
        String first = digest(id, 3, tea, milk);
        assertThat(first).matches("[A-Za-z0-9_-]{43}");
        assertThat(digest(id, 3, milk, tea)).isEqualTo(first);
        sells(tea, "120000.00", "VND", "ACTIVE");
        assertThat(digest(id, 3, tea, milk)).isEqualTo(first);
        stock.put(store, Map.of("TEA", new StockFacts(false, null, false, 0)));
        assertThat(digest(id, 3, tea, milk)).as("no stock record, but a current price").isEqualTo(first);
    }

    @Test
    @DisplayName("the formula is pinned: a value that changes here needs another FORMULA")
    void formula() {
        CartLine line = new CartLine(UUID.fromString("22222222-2222-4222-8222-222222222222"), tea.item(), new Quantity(2), priced("1"), null);
        assertThat(digest(CartId.of(UUID.fromString("11111111-1111-4111-8111-111111111111")), 3, line))
                .isEqualTo("aC9KbJaYcmDvb-HvDd-Ap0oSPACkT51GUijJ23JEMgo");
    }

    @Test
    @DisplayName("another cart, version, line, quantity, price or currency gives another one")
    void different() {
        Set<String> all = new HashSet<>();
        all.add(digest(id, 3, tea, milk));
        all.add(digest(CartId.newCartId(), 3, tea, milk));
        all.add(digest(id, 4, tea, milk));
        all.add(digest(id, 3, tea));
        all.add(digest(id, 3, new CartLine(tea.id(), tea.item(), new Quantity(3), tea.snapshot(), null), milk));
        sells(tea, "120001", "VND", "ACTIVE");
        all.add(digest(id, 3, tea, milk));
        sells(tea, "120000", "USD", "ACTIVE");
        all.add(digest(id, 3, tea, milk));
        assertThat(all).hasSize(7).doesNotContainNull();
    }

    @Test
    @DisplayName("none for an empty cart, or when one line has no current price: broken, missing in the answer, or not on sale")
    void none() {
        assertThat(digest(id, 3)).isNull();
        sells(milk, null, "VND", "ACTIVE");
        assertThat(digest(id, 3, tea, milk)).isNull();
        sells(milk, "30000", "VND", "INACTIVE");
        assertThat(digest(id, 3, tea, milk)).isNull();
        skus.remove("MILK");
        assertThat(digest(id, 3, tea, milk)).isNull();
        assertThat(PricesDigest.of(Cart.empty(CustomerId.newCustomerId()), CartPage.of(List.of(tea), CartFacts.UNKNOWN))).isNull();
    }
}
