package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.model.StoreFacts.SkuFacts;
import com.dotran.oms.core.domain.id.StoreId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.dotran.oms.cart.domain.model.LineFlag.CURRENCY_MISMATCH;
import static com.dotran.oms.cart.domain.model.LineFlag.INSUFFICIENT_STOCK;
import static com.dotran.oms.cart.domain.model.LineFlag.NOT_ORDERABLE;
import static com.dotran.oms.cart.domain.model.LineFlag.PRICE_CHANGED;
import static com.dotran.oms.cart.domain.model.LineFlag.PRICE_INVALID;
import static com.dotran.oms.cart.domain.model.LineFlag.PRICE_UNKNOWN;
import static com.dotran.oms.cart.domain.model.LineFlag.PRODUCT_INACTIVE;
import static com.dotran.oms.cart.domain.model.LineFlag.STOCK_UNKNOWN;
import static com.dotran.oms.cart.domain.model.LineFlag.UNKNOWN_SKU;
import static com.dotran.oms.cart.support.TestItems.item;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("The cart page (BR-CRT-03, BR-CAT-04, BR-ORD-04)")
class CartPageTest {

    private final StoreId store = StoreId.newStoreId();
    private final List<CartLine> lines = new ArrayList<>();
    private final Map<StoreId, StoreFacts> stores = new HashMap<>();
    private final Map<StoreId, Map<String, StockFacts>> stock = new HashMap<>();

    /** A line whose item is on sale at its saved price, with plenty of stock. */
    private CartLine line(StoreId in, String sku, int quantity, String price, String currency) {
        CartLine line = new CartLine(UUID.randomUUID(), item(in, sku), new Quantity(quantity),
                new ItemSnapshot("Saved shop", "Saved name", null, "saved.webp", new BigDecimal(price), currency), null);
        lines.add(line);
        stores.computeIfAbsent(in, id -> open(currency));
        sells(line, price, currency, "ACTIVE", "ACTIVE");
        has(line, 99);
        return line;
    }

    private CartLine tea(int quantity) {
        return line(store, "TEA", quantity, "120000", "VND");
    }

    private static StoreFacts open(String currency) {
        return new StoreFacts(true, "Shop now", "ACTIVE", currency, true, List.of(), new HashMap<>());
    }

    private void sells(CartLine line, String price, String currency, String status, String productStatus) {
        stores.get(line.item().storeId()).skus().put(line.item().sku().value(), new SkuFacts(true,
                line.item().productId().getValue(), "Name now", "Large", "now.webp", price == null ? null : new BigDecimal(price),
                currency, status, productStatus));
    }

    private void has(CartLine line, int available) {
        stock.computeIfAbsent(line.item().storeId(), id -> new HashMap<>()).put(line.item().sku().value(),
                new StockFacts(true, line.item().productId().getValue(), true, available));
    }

    private void store(String merchantStatus, String currency, boolean open, String... reasons) {
        stores.computeIfPresent(store, (id, old) ->
                new StoreFacts(true, "Shop now", merchantStatus, currency, open, List.of(reasons), old.skus()));
    }

    private CartPage page() {
        return CartPage.of(lines, new CartFacts(stores, stock));
    }

    private CartPage.Line only() {
        return page().stores().get(0).lines().get(0);
    }

    private void saved(CartPage.Line line) {
        assertThat(line.shown()).isEqualTo(line.saved().snapshot());
    }

    @Test
    @DisplayName("all is well: the facts of now, no flag")
    void fine() {
        tea(2);
        CartPage page = page();
        assertThat(page.checkoutBlocked()).isFalse();
        assertThat(page.stores()).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("Shop now");
            assertThat(s.flags()).isEmpty();
            assertThat(s.subtotal()).isEqualByComparingTo("240000");
        });
        assertThat(only().shown().productName()).isEqualTo("Name now");
        assertThat(only().flags()).isEmpty();
        assertThat(only().availableQuantity()).isNull();
        assertThat(page.total()).isEqualByComparingTo("240000");
        assertThat(page.currency()).isEqualTo("VND");
    }

    @Test
    @DisplayName("no answer from either service: the saved facts, marked unknown, nothing blocked")
    void unknown() {
        tea(2);
        CartPage page = CartPage.of(lines, CartFacts.UNKNOWN);
        assertThat(page.checkoutBlocked()).isFalse();
        CartPage.Store shop = page.stores().get(0);
        assertThat(shop.flags()).containsExactly(StoreFlag.STORE_UNKNOWN);
        assertThat(shop.name()).isEqualTo("Saved shop");
        assertThat(shop.lines().get(0).flags()).containsExactlyInAnyOrder(PRICE_UNKNOWN, STOCK_UNKNOWN);
        saved(shop.lines().get(0));
        assertThat(page.total()).isEqualByComparingTo("240000");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "ACTIVE,true,-,", "SUSPENDED,true,-,MERCHANT_SUSPENDED", "ACTIVE,false,STORE_NOT_ACTIVE,STORE_INACTIVE",
            "ACTIVE,false,OUTSIDE_HOURS,STORE_CLOSED", "ACTIVE,false,CLOSED_WINDOW,STORE_CLOSED",
            "ACTIVE,false,INVALID_SCHEDULE,STORE_CLOSED", "ACTIVE,false,SOMETHING_NEW,STORE_CLOSED", "ACTIVE,false,-,STORE_CLOSED",
            "SUSPENDED,false,STORE_NOT_ACTIVE;OUTSIDE_HOURS,MERCHANT_SUSPENDED;STORE_INACTIVE;STORE_CLOSED"})
    @DisplayName("a store: suspended, inactive or closed blocks; not open for an unknown reason is closed")
    void storeFlags(String merchant, boolean open, String reasons, String expected) {
        tea(1);
        store(merchant, "VND", open, reasons == null ? new String[0] : reasons.split(";"));
        CartPage.Store shop = page().stores().get(0);
        assertThat(shop.flags()).extracting(Enum::name)
                .containsExactlyElementsOf(expected == null ? List.of() : List.of(expected.split(";")));
        assertThat(shop.blocked()).isEqualTo(expected != null);
        assertThat(page().checkoutBlocked()).isEqualTo(expected != null);
        assertThat(shop.lines().get(0).blocked()).as("only its own flags").isFalse();
    }

    @Test
    @DisplayName("UNKNOWN_SKU: store or item not found, another product, no stock record; saved facts, no stock flag")
    void gone() {
        CartLine tea = tea(1);
        stores.put(store, new StoreFacts(false, null, null, null, null, List.of(), Map.of()));
        assertThat(only().flags()).containsExactly(UNKNOWN_SKU);
        assertThat(page().stores().get(0).name()).isEqualTo("Saved shop");
        assertThat(page().stores().get(0).flags()).isEmpty();
        assertThat(page().checkoutBlocked()).isTrue();

        stores.put(store, open("VND"));
        stores.get(store).skus().put("TEA", new SkuFacts(false, null, null, null, null, null, null, null, null));
        assertThat(only().flags()).containsExactly(UNKNOWN_SKU);
        saved(only());
        stores.get(store).skus().put("TEA", new SkuFacts(true, UUID.randomUUID(), "Coffee", null, null, BigDecimal.ONE, "VND",
                "ACTIVE", "ACTIVE"));
        assertThat(only().flags()).containsExactly(UNKNOWN_SKU);
        saved(only());

        sells(tea, "120000", "VND", "ACTIVE", "ACTIVE");
        for (StockFacts none : List.of(new StockFacts(false, null, false, 0), new StockFacts(true, UUID.randomUUID(), true, 9))) {
            stock.get(store).put("TEA", none);
            assertThat(only().flags()).containsExactly(UNKNOWN_SKU);
            assertThat(only().availableQuantity()).isNull();
        }
    }

    @Test
    @DisplayName("PRODUCT_INACTIVE: the SKU or the product is not on sale; it keeps the saved name, photo and price")
    void inactive() {
        CartLine tea = tea(1);
        for (String[] status : new String[][]{{"INACTIVE", "ACTIVE"}, {"ACTIVE", "DRAFT"}, {"ACTIVE", "NEW_ONE"}}) {
            sells(tea, "99", "VND", status[0], status[1]);
            assertThat(only().flags()).containsExactly(PRODUCT_INACTIVE);
            assertThat(only().blocked()).isTrue();
            saved(only());
        }
    }

    @Test
    @DisplayName("PRICE_CHANGED shows the new price and does not block; 120000.00 is no change")
    void priceChanged() {
        CartLine tea = tea(2);
        sells(tea, "120000.00", "VND", "ACTIVE", "ACTIVE");
        assertThat(only().flags()).isEmpty();
        sells(tea, "125000", "VND", "ACTIVE", "ACTIVE");
        assertThat(only().flags()).containsExactly(PRICE_CHANGED);
        assertThat(only().total()).isEqualByComparingTo("250000");
        assertThat(only().saved().snapshot().price()).isEqualByComparingTo("120000");
        assertThat(page().checkoutBlocked()).isFalse();
    }

    @Test
    @DisplayName("PRICE_INVALID: the item has no usable price now; it blocks. PRICE_UNKNOWN: it is missing in the answer; it does not")
    void noPrice() {
        CartLine tea = tea(1);
        for (String price : new String[]{null, "-1", "1.005"}) {
            sells(tea, price, "VND", "ACTIVE", "ACTIVE");
            assertThat(only().flags()).containsExactly(PRICE_INVALID);
            assertThat(only().current()).isFalse();
            assertThat(page().checkoutBlocked()).isTrue();
            saved(only());
        }
        sells(tea, "120000", null, "ACTIVE", "ACTIVE");
        assertThat(only().flags()).containsExactlyInAnyOrder(CURRENCY_MISMATCH, PRICE_INVALID);
        stores.get(store).skus().put("TEA", new SkuFacts(true, tea.item().productId().getValue(), "a".repeat(256), null, null,
                new BigDecimal("120000"), "VND", "ACTIVE", "ACTIVE"));
        assertThat(only().flags()).as("a name that cannot be saved").containsExactly(PRICE_INVALID);
        stores.get(store).skus().clear();
        assertThat(only().flags()).containsExactly(PRICE_UNKNOWN);
        assertThat(page().checkoutBlocked()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"VND,VND,false", "USD,VND,true", "-,VND,true", "XYZ,XYZ,true", "XXX,XXX,true", "vnd,vnd,true"})
    @DisplayName("CURRENCY_MISMATCH: the store's currency is another one, missing, or has no minor units")
    void currency(String storeCurrency, String skuCurrency, boolean mismatch) {
        CartLine tea = tea(1);
        store("ACTIVE", storeCurrency, true);
        sells(tea, "120000", skuCurrency, "ACTIVE", "ACTIVE");
        assertThat(only().flags().contains(CURRENCY_MISMATCH)).isEqualTo(mismatch);
        assertThat(page().checkoutBlocked()).isEqualTo(mismatch);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"3,0,true,0", "3,2,true,2", "3,3,false,3", "5,5,false,5", "3,6,false,-", "50,20,true,-",
            "99,99,false,-"})
    @DisplayName("stock: too little blocks; the number is told only up to 5")
    void stock(int quantity, int available, boolean blocked, Integer told) {
        has(tea(quantity), available);
        assertThat(only().flags().contains(INSUFFICIENT_STOCK)).isEqualTo(blocked);
        assertThat(only().blocked()).isEqualTo(blocked);
        assertThat(only().availableQuantity()).isEqualTo(told);
    }

    @Test
    @DisplayName("NOT_ORDERABLE: the stock record is inactive; STOCK_UNKNOWN never blocks and is never sold out")
    void stockRecord() {
        CartLine tea = tea(1);
        stock.get(store).put("TEA", new StockFacts(true, tea.item().productId().getValue(), false, 3));
        assertThat(only().flags()).containsExactly(NOT_ORDERABLE);
        assertThat(only().availableQuantity()).isNull();
        stock.clear();
        assertThat(only().flags()).containsExactly(STOCK_UNKNOWN);
        assertThat(only().blocked()).isFalse();
    }

    @Test
    @DisplayName("money: each line is rounded half up to the currency's minor units, then added")
    void rounding() {
        line(store, "A", 1, "100.50", "JPY");
        line(store, "B", 3, "100.50", "JPY");
        CartPage.Store shop = page().stores().get(0);
        assertThat(shop.lines()).extracting(CartPage.Line::total).containsExactly(new BigDecimal("101"), new BigDecimal("302"));
        assertThat(shop.subtotal()).isEqualTo(new BigDecimal("403"));
    }

    @Test
    @DisplayName("two currencies: no total; each store keeps its own, unless its lines differ")
    void twoCurrencies() {
        tea(1);
        StoreId abroad = StoreId.newStoreId();
        line(abroad, "TOY", 1, "10.99", "USD");
        CartPage page = page();
        assertThat(page.total()).isNull();
        assertThat(page.currency()).isNull();
        assertThat(page.stores()).extracting(CartPage.Store::currency).containsExactly("VND", "USD");
        line(abroad, "TEA", 1, "5", "EUR");
        assertThat(page().stores().get(1).subtotal()).isNull();
    }

    @Test
    @DisplayName("stores in the order of their first line, lines in the order they were added; blocked lines count too")
    void order() {
        StoreId second = StoreId.newStoreId();
        tea(1);
        line(second, "X", 1, "10", "VND");
        CartLine milk = line(store, "MILK", 1, "20", "VND");
        has(milk, 0);
        CartPage page = page();
        assertThat(page.stores()).extracting(CartPage.Store::storeId).containsExactly(store, second);
        assertThat(page.stores().get(0).lines()).extracting(l -> l.saved().item().sku().value()).containsExactly("TEA", "MILK");
        assertThat(page.total()).isEqualByComparingTo("120030");
        assertThat(page.checkoutBlocked()).isTrue();
        assertThat(page.stores().get(0).blocked()).isFalse();
    }

    @Test
    @DisplayName("an empty cart: nothing, not blocked")
    void empty() {
        assertThat(CartPage.of(List.of(), CartFacts.UNKNOWN)).isEqualTo(new CartPage(List.of(), null, null, false));
    }
}
