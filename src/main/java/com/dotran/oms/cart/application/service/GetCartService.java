package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.CartFactsClient;
import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.CartView;
import com.dotran.oms.cart.application.dto.ClosedCart;
import com.dotran.oms.cart.application.dto.OpenCart;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.usecase.GetCartUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartFacts;
import com.dotran.oms.cart.domain.model.CartLine;
import com.dotran.oms.cart.domain.model.CartPage;
import com.dotran.oms.cart.domain.model.PricesDigest;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The cart page. Opening it is activity (BR-CRT-05), noted at most once an hour, so that most views write nothing. The
 * connection is given back before the other services are asked; whatever they do, the page is answered.
 */
@UseCase
@RequiredArgsConstructor
public class GetCartService implements GetCartUseCase {

    /** For the service token and both calls together. */
    static final Duration TIME_FOR_FACTS = Duration.ofSeconds(2);
    private static final int PASSES = 2;

    private final CartTransactions transactions;
    private final CartRepository carts;
    private final CartFactsClient client;

    private record Stored(Optional<Cart> live, Optional<ClosedCart> closed) {
    }

    @Override
    public CartView get(CustomerId customerId) {
        Stored stored = transactions.write(() -> open(customerId));
        List<CartLine> lines = stored.live().map(Cart::getLines).orElse(List.of());
        CartFacts facts = lines.isEmpty() ? CartFacts.UNKNOWN : client.cartFactsOf(itemsOf(lines), TIME_FOR_FACTS);
        CartPage page = CartPage.of(lines, facts);
        return new CartView(stored.live().map(CartSummary::of).orElseGet(() -> CartSummary.none(customerId)),
                stored.live().map(Cart::getStatus).orElse(null), page,
                stored.live().map(cart -> PricesDigest.of(cart, page)).orElse(null), stored.closed().orElse(null));
    }

    private Stored open(CustomerId customerId) {
        for (int pass = 0; pass < PASSES; pass++) {
            Optional<OpenCart> open = carts.findOpen(customerId);
            if (open.isEmpty()) {
                return new Stored(Optional.empty(), carts.newestClosed(customerId));
            }
            Cart cart = open.get().cart();
            if (open.get().overdue()) {
                if (carts.closeIfOverdue(cart.getId())) {
                    return new Stored(Optional.empty(), carts.newestClosed(customerId));
                }
            } else if (!open.get().stale() || carts.noteActivity(cart.getId())) {
                return new Stored(Optional.of(cart), Optional.empty());
            }
            // The job, another device or a checkout was faster: read what it left.
        }
        throw new CartRefusedException(Refusal.CART_BUSY);
    }

    private static List<StoreItems> itemsOf(List<CartLine> lines) {
        Map<StoreId, StoreItems> byStore = new LinkedHashMap<>();
        for (CartLine line : lines) {
            List<SkuCode> skus = byStore.computeIfAbsent(line.item().storeId(),
                    store -> new StoreItems(line.item().merchantId(), store, new ArrayList<>())).skus();
            skus.add(line.item().sku());
        }
        return List.copyOf(byStore.values());
    }
}
