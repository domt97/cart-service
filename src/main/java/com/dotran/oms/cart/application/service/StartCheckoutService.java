package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.CartFactsClient;
import com.dotran.oms.cart.application.command.StartCheckoutCmd;
import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.cart.application.dto.FoundCheckout;
import com.dotran.oms.cart.application.dto.OpenCart;
import com.dotran.oms.cart.application.dto.StartedCheckout;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.StartCheckoutUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartPage;
import com.dotran.oms.cart.domain.model.PricesDigest;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;

import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Orders the cart the page shows (BR-CRT-03, 04, 08, BR-ORD-05). The order of the refusals is the contract's. Two transactions: the
 * other services are asked between them, without a connection; what may have changed meanwhile is checked again under the cart's lock.
 */
@UseCase
@RequiredArgsConstructor
public class StartCheckoutService implements StartCheckoutUseCase {

    private final CartTransactions transactions;
    private final CartRepository carts;
    private final CheckoutRepository checkouts;
    private final CartFactsClient client;
    private final CheckoutSwitch checkoutSwitch;

    @Override
    public StartedCheckout start(StartCheckoutCmd cmd) {
        ExpectedUser.check(cmd.key().customerId(), cmd.expectedUser());
        Looked looked = transactions.write(() -> look(cmd));
        if (looked.earlier() != null) {
            return looked.earlier();
        }
        // After the commit: an overdue cart may have been closed.
        Cart cart = looked.cart().orElseThrow(() -> new CartRefusedException(Refusal.CART_CHANGED));
        checkCanBeOrderedNow(cart, cmd.pricesDigest());
        return transactions.write(() -> order(cmd)).orElseThrow(() -> new CartRefusedException(Refusal.CART_CHANGED));
    }

    /** @param cart empty when there is none that can be ordered */
    private record Looked(StartedCheckout earlier, Optional<Cart> cart) {
    }

    private Looked look(StartCheckoutCmd cmd) {
        // The cart first: each statement sees its own moment. The other way round, a first press that commits in between would make
        // this one hear CART_CHANGED, although its order exists.
        Optional<OpenCart> open = carts.findOpen(cmd.key().customerId());
        Optional<StartedCheckout> earlier = earlier(cmd);
        if (earlier.isPresent()) {
            return new Looked(earlier.get(), Optional.empty());
        }
        if (!checkoutSwitch.open()) {
            throw new CartRefusedException(Refusal.CHECKOUT_NOT_OPEN);
        }
        if (open.isEmpty()) {
            return new Looked(null, Optional.empty());
        }
        Cart cart = open.get().cart();
        if (open.get().overdue()) {
            carts.closeIfOverdue(cart.getId());
            return new Looked(null, Optional.empty());
        }
        cart.checkCanBeOrdered(cmd.key().cartId(), cmd.key().cartVersion());
        if (!cart.getLines().stream().map(line -> line.item().storeId()).collect(Collectors.toSet()).equals(cmd.quotes().keySet())) {
            throw new QuotesDoNotMatchException();
        }
        return new Looked(null, Optional.of(cart));
    }

    /** The checkout of this very cart and version: the first request counts, whatever this one says. */
    private Optional<StartedCheckout> earlier(StartCheckoutCmd cmd) {
        Optional<FoundCheckout> found = checkouts.find(cmd.key(), cmd.delivery());
        if (found.isPresent() && found.get().otherDelivery()) {
            throw new CartRefusedException(Refusal.CHECKOUT_CONTENT_CHANGED);
        }
        return found.map(checkout -> new StartedCheckout(checkout.state(), true));
    }

    private void checkCanBeOrderedNow(Cart cart, String shownDigest) {
        CartPage page = CartPage.of(cart.getLines(),
                client.cartFactsOf(StoreItems.of(cart.getLines()), GetCartService.TIME_FOR_FACTS));
        if (page.checkoutBlocked()) {
            throw new CartRefusedException(Refusal.CHECKOUT_BLOCKED);
        }
        String digest = PricesDigest.of(cart, page);
        if (digest == null) {
            throw new CartRefusedException(Refusal.PRICE_UNKNOWN);
        }
        if (!digest.equals(shownDigest)) {
            throw new CartRefusedException(Refusal.PRICES_CHANGED);
        }
    }

    /** Empty when the cart has ended meanwhile: that must be committed. */
    private Optional<StartedCheckout> order(StartCheckoutCmd cmd) {
        Optional<Cart> cart = carts.lockLive(cmd.key().customerId());
        // After the lock: a press that waited for it finds what the first one did.
        Optional<StartedCheckout> earlier = earlier(cmd);
        if (earlier.isPresent() || cart.isEmpty()) {
            return earlier;
        }
        cart.get().checkCanBeOrdered(cmd.key().cartId(), cmd.key().cartVersion());
        checkouts.start(cart.get(), cmd.delivery(), cmd.quotes());
        return Optional.of(new StartedCheckout(new CheckoutState(cmd.key().cartId(), cmd.key().cartVersion(),
                StoredCheckout.Status.PLACING, null), false));
    }
}
