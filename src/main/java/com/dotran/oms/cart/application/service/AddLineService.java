package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.StoreFactsClient;
import com.dotran.oms.cart.application.command.AddLineCmd;
import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.ChangedLine;
import com.dotran.oms.cart.application.dto.StoreFacts;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.application.repository.AddKeyRepository;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.usecase.AddLineUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.ItemSnapshot;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Adds an item once per {@code Idempotency-Key} (ADR 0011). In the contract's order: the key (a repeat is answered without
 * asking stores-service), the item, the limits. No database connection is held while stores-service is asked. A refused add
 * leaves its key free, because the key is taken in the same transaction as the line.
 */
@UseCase
@RequiredArgsConstructor
public class AddLineService implements AddLineUseCase {

    /** For the service token and the call together. */
    static final Duration TIME_FOR_FACTS = Duration.ofMillis(1500);
    private static final int PASSES = 2;

    private final CartTransactions transactions;
    private final CartRepository carts;
    private final AddKeyRepository keys;
    private final StoreFactsClient stores;

    @Override
    public ChangedLine add(AddLineCmd cmd) {
        ExpectedUser.check(cmd.customerId(), cmd.expectedUser());
        Optional<ChangedLine> repeated = transactions.read(() -> repeated(cmd));
        if (repeated.isPresent()) {
            return repeated.get();
        }
        ItemSnapshot snapshot = snapshotOf(cmd.item());
        for (int pass = 0; pass < PASSES; pass++) {
            try {
                return transactions.write(() -> addOnce(cmd, snapshot));
            } catch (LostRaceException e) {
                // rolled back, the key included: once more on what the other transaction left
            }
        }
        throw new CartRefusedException(Refusal.CART_BUSY);
    }

    private ChangedLine addOnce(AddLineCmd cmd, ItemSnapshot snapshot) {
        if (!keys.insertIfAbsent(cmd)) {
            // The same add won meanwhile. No key any more: it was an old one, deleted just now.
            return repeated(cmd).orElseThrow(LostRaceException::new);
        }
        Cart cart = liveOrNew(cmd);
        cart.add(cmd.item(), cmd.quantity(), snapshot).ifPresent(change -> carts.save(cart, change));
        return answer(cart, cmd.item());
    }

    private Cart liveOrNew(AddLineCmd cmd) {
        return carts.lockLive(cmd.customerId()).orElseGet(() -> {
            Cart created = Cart.empty(cmd.customerId());
            // Not stored: another first add won, so its cart is the one. Closed again already: a new pass.
            return carts.insertIfNoneLive(created) ? created
                    : carts.lockLive(cmd.customerId()).orElseThrow(LostRaceException::new);
        });
    }

    /** The cart as it is now, when this add was made before. */
    private Optional<ChangedLine> repeated(AddLineCmd cmd) {
        return keys.usedForSameAdd(cmd).map(same -> {
            if (!same) {
                throw new CartRefusedException(Refusal.IDEMPOTENCY_KEY_REUSED);
            }
            return carts.findLive(cmd.customerId()).map(cart -> answer(cart, cmd.item()))
                    .orElseGet(() -> new ChangedLine(CartSummary.none(cmd.customerId()), null));
        });
    }

    private static ChangedLine answer(Cart cart, Item item) {
        return new ChangedLine(CartSummary.of(cart), cart.lineOf(item).orElse(null));
    }

    /** An item that is on sale, also when it cannot be bought right now (closed, sold out): the cart page flags that. */
    private ItemSnapshot snapshotOf(Item item) {
        StoreFacts store = stores.factsOf(List.of(new StoreItems(item.merchantId(), item.storeId(), List.of(item.sku()))),
                TIME_FOR_FACTS).map(facts -> facts.get(item.storeId())).orElseThrow(AddLineService::unavailable);
        if (!store.found()) {
            throw new CartRefusedException(Refusal.ITEM_NOT_FOUND);
        }
        StoreFacts.SkuFacts sku = store.skus().get(item.sku().value());
        if (sku == null) {
            throw unavailable();
        }
        if (!sku.onSale() || !item.productId().getValue().equals(sku.productId())) {
            throw new CartRefusedException(Refusal.ITEM_NOT_FOUND);
        }
        try {
            return new ItemSnapshot(store.name(), sku.productName(), sku.skuName(), sku.thumbnailUrl(), sku.price(),
                    sku.currency());
        } catch (IllegalArgumentException e) {
            throw unavailable();
        }
    }

    private static CartRefusedException unavailable() {
        return new CartRefusedException(Refusal.STORE_UNAVAILABLE);
    }

    /** Rolls the pass back. */
    private static final class LostRaceException extends RuntimeException {
        private LostRaceException() {
            super("lost a race", null, false, false);
        }
    }
}
