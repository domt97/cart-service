package com.dotran.oms.cart.infrastructure.rest.mapper;

import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.CartView;
import com.dotran.oms.cart.application.dto.ClosedCart;
import com.dotran.oms.cart.domain.model.CartPage;
import com.dotran.oms.cart.domain.model.ItemSnapshot;
import com.dotran.oms.cart.domain.model.Note;
import com.dotran.oms.cart.infrastructure.rest.dto.CartResponse;
import lombok.experimental.UtilityClass;

import java.math.BigDecimal;
import java.util.List;

@UtilityClass
public class CartPageMapper {

    public static CartResponse toResponse(CartView view) {
        CartSummary cart = view.summary();
        CartPage page = view.page();
        List<CartResponse.Store> stores = page.stores().stream().map(CartPageMapper::store).toList();
        return new CartResponse(cart.customerId().getValue(), cart.cartId() == null ? null : cart.cartId().getValue(),
                view.status(), cart.version(), cart.itemCount(), cart.lineCount(), stores, plain(page.total()), page.currency(),
                page.checkoutBlocked(), view.pricesDigest(), closed(view.closedCart()));
    }

    private static CartResponse.Store store(CartPage.Store store) {
        return new CartResponse.Store(store.merchantId().getValue(), store.storeId().getValue(), store.name(), store.flags(),
                store.blocked(), store.currency(), plain(store.subtotal()), store.lines().stream().map(CartPageMapper::line).toList());
    }

    private static CartResponse.Line line(CartPage.Line line) {
        ItemSnapshot shown = line.shown();
        return new CartResponse.Line(line.saved().id(), line.saved().item().productId().getValue(),
                line.saved().item().sku().value(), shown.productName(), shown.skuName(), shown.thumbnailUrl(),
                line.saved().quantity().value(), text(line.saved().note()), plain(shown.price()), shown.currency(), plain(line.total()),
                plain(line.saved().snapshot().price()), line.availableQuantity(), line.flags(), line.blocked());
    }

    private static String text(Note note) {
        return note == null ? null : note.value();
    }

    private static CartResponse.ClosedCart closed(ClosedCart cart) {
        return cart == null ? null : new CartResponse.ClosedCart(cart.cartId().getValue(), cart.closedAt(), cart.itemCount());
    }

    /** 120000.00 as 120000, and never as 1.2E+5. */
    private static BigDecimal plain(BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        BigDecimal exact = amount.stripTrailingZeros();
        return exact.scale() < 0 ? exact.setScale(0) : exact;
    }
}
