package com.dotran.oms.cart.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;

/**
 * The cart as the customer sees it: current prices, and flags for what is wrong (BR-CRT-03; the table of flags is in
 * oms-workspace {@code integration.md}). A fact that is not known never blocks the checkout. The rules are those of
 * order-service's {@code QuoteReasonMapper}. A cart without a blocking flag can still be refused at checkout: for what is
 * unknown here, and for what a cart does not see (the store's daily cap, its code, a change in between).
 *
 * @param stores          in the order of their first added line
 * @param total           of every line, blocked ones too; null, as {@code currency}, with more than one currency or no line
 * @param checkoutBlocked a store or a line is blocked
 */
public record CartPage(List<Store> stores, BigDecimal total, String currency, boolean checkoutBlocked) {

    /** @param blocked by its own flags, not by those of a line */
    public record Store(MerchantId merchantId, StoreId storeId, String name, Set<StoreFlag> flags, boolean blocked,
                        BigDecimal subtotal, String currency, List<Line> lines) {
    }

    /**
     * @param shown             name, photo and price of now, or the saved ones when there are none or the item is not on sale
     * @param current           the price shown is the one of now
     * @param availableQuantity only from 0 to {@value #SHOWN_STOCK} (BR-CAT-04), else null
     */
    public record Line(CartLine saved, ItemSnapshot shown, boolean current, BigDecimal total, Integer availableQuantity,
                       Set<LineFlag> flags, boolean blocked) {
    }

    private record Shown(ItemSnapshot snapshot, boolean current) {
    }

    private static final int SHOWN_STOCK = 5;
    private static final String STORE_NOT_ACTIVE = "STORE_NOT_ACTIVE";
    private static final Set<String> CLOSED_REASONS = Set.of("OUTSIDE_HOURS", "CLOSED_WINDOW", "INVALID_SCHEDULE");

    private record Money(BigDecimal amount, String currency) {
        private static final Money NONE = new Money(null, null);
    }

    public static CartPage of(Collection<CartLine> lines, CartFacts facts) {
        Map<StoreId, List<CartLine>> byStore = new LinkedHashMap<>();
        lines.forEach(line -> byStore.computeIfAbsent(line.item().storeId(), id -> new ArrayList<>()).add(line));
        List<Store> stores = byStore.values().stream().map(ofStore -> store(ofStore, facts)).toList();
        List<Line> all = stores.stream().flatMap(store -> store.lines().stream()).toList();
        Money total = sum(all);
        return new CartPage(stores, total.amount(), total.currency(),
                stores.stream().anyMatch(Store::blocked) || all.stream().anyMatch(Line::blocked));
    }

    private static Store store(List<CartLine> saved, CartFacts facts) {
        CartLine first = saved.get(0);
        Optional<StoreFacts> now = facts.store(first.item().storeId());
        Set<StoreFlag> flags = now.map(CartPage::flagsOf).orElseGet(() -> EnumSet.of(StoreFlag.STORE_UNKNOWN));
        List<Line> lines = saved.stream().map(line -> line(line, now, facts.stockOf(line.item()))).toList();
        Money subtotal = sum(lines);
        return new Store(first.item().merchantId(), first.item().storeId(),
                now.map(StoreFacts::name).orElse(first.snapshot().storeName()), flags,
                flags.stream().anyMatch(StoreFlag::isBlocking), subtotal.amount(), subtotal.currency(), lines);
    }

    /** None for a store that was not found: its lines are UNKNOWN_SKU. */
    private static Set<StoreFlag> flagsOf(StoreFacts store) {
        Set<StoreFlag> flags = EnumSet.noneOf(StoreFlag.class);
        if (!store.found()) {
            return flags;
        }
        if ("SUSPENDED".equals(store.merchantStatus())) {
            flags.add(StoreFlag.MERCHANT_SUSPENDED);
        }
        boolean inactive = store.reasons().contains(STORE_NOT_ACTIVE);
        if (inactive) {
            flags.add(StoreFlag.STORE_INACTIVE);
        }
        // Not open for no reason we know: closed, never open by accident.
        if (store.reasons().stream().anyMatch(CLOSED_REASONS::contains) || !store.open() && !inactive) {
            flags.add(StoreFlag.STORE_CLOSED);
        }
        return flags;
    }

    private static Line line(CartLine saved, Optional<StoreFacts> store, Optional<StockFacts> stock) {
        Set<LineFlag> flags = EnumSet.noneOf(LineFlag.class);
        Shown now = shown(saved, store, flags);
        ItemSnapshot shown = now.snapshot();
        Integer available = null;
        if (!flags.contains(LineFlag.UNKNOWN_SKU)) {
            available = available(saved, stock, flags);
        }
        BigDecimal total = shown.price().multiply(BigDecimal.valueOf(saved.quantity().value()));
        OptionalInt minorUnits = CurrencyRules.minorUnits(shown.currency());
        return new Line(saved, shown, now.current(), minorUnits.isPresent() ? total.setScale(minorUnits.getAsInt(), RoundingMode.HALF_UP) : total,
                available, flags, flags.stream().anyMatch(LineFlag::isBlocking));
    }

    /** Adds the flags of the catalog. */
    private static Shown shown(CartLine saved, Optional<StoreFacts> store, Set<LineFlag> flags) {
        if (store.isPresent() && !store.get().found()) {
            flags.add(LineFlag.UNKNOWN_SKU);
            return new Shown(saved.snapshot(), false);
        }
        StoreFacts.SkuFacts sku = store.map(facts -> facts.skus().get(saved.item().sku().value())).orElse(null);
        if (sku == null) {
            flags.add(LineFlag.PRICE_UNKNOWN);
            return new Shown(saved.snapshot(), false);
        }
        if (!sku.found() || !saved.item().productId().getValue().equals(sku.productId())) {
            flags.add(LineFlag.UNKNOWN_SKU);
            return new Shown(saved.snapshot(), false);
        }
        String storeCurrency = store.get().currency();
        if (CurrencyRules.minorUnits(storeCurrency).isEmpty() || !storeCurrency.equals(sku.currency())) {
            flags.add(LineFlag.CURRENCY_MISMATCH);
        }
        if (!sku.onSale()) {
            flags.add(LineFlag.PRODUCT_INACTIVE);
            return new Shown(saved.snapshot(), false);
        }
        try {
            ItemSnapshot now = new ItemSnapshot(store.get().name(), sku.productName(), sku.skuName(), sku.thumbnailUrl(),
                    sku.price(), sku.currency());
            if (!now.price().equals(saved.snapshot().price()) || !now.currency().equals(saved.snapshot().currency())) {
                flags.add(LineFlag.PRICE_CHANGED);
            }
            return new Shown(now, true);
        } catch (IllegalArgumentException e) {
            flags.add(LineFlag.PRICE_INVALID);
            return new Shown(saved.snapshot(), false);
        }
    }

    /** Adds the flags of the stock. */
    private static Integer available(CartLine saved, Optional<StockFacts> stock, Set<LineFlag> flags) {
        if (stock.isEmpty()) {
            flags.add(LineFlag.STOCK_UNKNOWN);
            return null;
        }
        StockFacts now = stock.get();
        if (!now.found() || !saved.item().productId().getValue().equals(now.productId())) {
            flags.add(LineFlag.UNKNOWN_SKU);
            return null;
        }
        if (!now.orderable()) {
            flags.add(LineFlag.NOT_ORDERABLE);
            return null;
        }
        if (now.available() < saved.quantity().value()) {
            flags.add(LineFlag.INSUFFICIENT_STOCK);
        }
        return now.available() <= SHOWN_STOCK ? now.available() : null;
    }

    /** The rounded lines added up (BR-ORD-04); nothing when they have more than one currency. */
    private static Money sum(List<Line> lines) {
        Function<Line, String> currency = line -> line.shown().currency();
        if (lines.stream().map(currency).distinct().count() != 1) {
            return Money.NONE;
        }
        return new Money(lines.stream().map(Line::total).reduce(BigDecimal.ZERO, BigDecimal::add),
                currency.apply(lines.get(0)));
    }
}
