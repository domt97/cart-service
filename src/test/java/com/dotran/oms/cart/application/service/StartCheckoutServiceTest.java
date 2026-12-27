package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.CartFactsClient;
import com.dotran.oms.cart.application.command.StartCheckoutCmd;
import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.cart.application.dto.FoundCheckout;
import com.dotran.oms.cart.application.dto.OpenCart;
import com.dotran.oms.cart.application.dto.StartedCheckout;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.application.dto.StoredCheckout.Status;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.StartCheckoutUseCase.QuotesDoNotMatchException;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartFacts;
import com.dotran.oms.cart.domain.model.CartPage;
import com.dotran.oms.cart.domain.model.CartStatus;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.Delivery;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.PricesDigest;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.cart.domain.model.StockFacts;
import com.dotran.oms.cart.domain.model.StoreFacts;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.dotran.oms.cart.support.TestItems.item;
import static com.dotran.oms.cart.support.TestItems.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The contract's order of refusals: each test has the reason it expects and the next one, or more, true at once. */
@DisplayName("Starting a checkout")
class StartCheckoutServiceTest {

    private static final CustomerId LAN = CustomerId.newCustomerId();
    private static final Delivery DELIVERY = new Delivery(new Delivery.Address("1 Le Loi", null, null, null, "Hue", "VN", null), "Lan", "09");
    private static final UUID QUOTE = UUID.randomUUID();

    private final Item tea = item(StoreId.newStoreId(), "TEA");
    private final Cart cart = Cart.empty(LAN);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CartRepository carts = mock(CartRepository.class);
    private final CheckoutRepository checkouts = mock(CheckoutRepository.class);
    private final CartFactsClient client = mock(CartFactsClient.class);
    private final StartCheckoutService service = service(true);

    StartCheckoutServiceTest() {
        cart.add(tea, new Quantity(2), priced("1000"));
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(carts.findOpen(LAN)).thenReturn(Optional.of(new OpenCart(cart, false, false)));
        when(carts.lockLive(LAN)).thenReturn(Optional.of(cart));
        when(client.cartFactsOf(any(), any())).thenReturn(facts("1000", 99));
    }

    private StartCheckoutService service(boolean open) {
        return new StartCheckoutService(new CartTransactions(manager), carts, checkouts, client, new CheckoutSwitch(open));
    }

    /** @param price null: stores-service gave no answer */
    private CartFacts facts(String price, int stock) {
        UUID product = tea.productId().getValue();
        return new CartFacts(price == null ? Map.of() : Map.of(tea.storeId(), new StoreFacts(true, "Shop", "ACTIVE", "VND", true, List.of(),
                Map.of("TEA", new StoreFacts.SkuFacts(true, product, "Tea", null, null, new BigDecimal(price), "VND", "ACTIVE", "ACTIVE")))),
                Map.of(tea.storeId(), Map.of("TEA", new StockFacts(true, product, true, stock))));
    }

    private String digest() {
        return PricesDigest.of(cart, CartPage.of(cart.getLines(), facts("1000", 99)));
    }

    private StartCheckoutCmd cmd(CartId id, long version, String digest, StoreId... quoted) {
        Map<StoreId, UUID> quotes = new HashMap<>();
        for (StoreId store : quoted) {
            quotes.put(store, QUOTE);
        }
        return new StartCheckoutCmd(new CheckoutKey(LAN, id, version), LAN, digest, DELIVERY, quotes);
    }

    private StartCheckoutCmd good() {
        return cmd(cart.getId(), 1, digest(), tea.storeId());
    }

    /** Another cart, version, digest and quotes: only what comes before the cart itself can be told. */
    private StartCheckoutCmd bad() {
        return cmd(CartId.newCartId(), 9, null, StoreId.newStoreId());
    }

    private void refused(Refusal refusal, StartCheckoutService by, StartCheckoutCmd cmd) {
        assertThatThrownBy(() -> by.start(cmd)).isInstanceOfSatisfying(CartRefusedException.class,
                e -> assertThat(e.getRefusal()).isEqualTo(refusal));
        verify(checkouts, never()).start(any(), any(), any());
    }

    private static Optional<FoundCheckout> found(Status status, boolean otherDelivery) {
        return Optional.of(new FoundCheckout(new CheckoutState(CartId.newCartId(), 1, status, null), otherDelivery));
    }

    private void beingOrdered() {
        Cart ordered = new Cart(cart.getId(), LAN, CartStatus.CHECKING_OUT, 1, cart.getLines());
        when(carts.findOpen(LAN)).thenReturn(Optional.of(new OpenCart(ordered, false, false)));
        when(carts.lockLive(LAN)).thenReturn(Optional.of(ordered));
    }

    @Test
    @DisplayName("everything as the page shows: started, with the services asked between the two transactions")
    void started() {
        assertThat(service.start(good())).isEqualTo(
                new StartedCheckout(new CheckoutState(cart.getId(), 1, Status.PLACING, null), false));
        InOrder order = inOrder(manager, carts, checkouts, client);
        order.verify(carts).findOpen(LAN);
        order.verify(checkouts).find(good().key(), DELIVERY);
        order.verify(manager).commit(any());
        order.verify(client).cartFactsOf(eq(List.of(new StoreItems(tea.merchantId(), tea.storeId(), List.of(tea.sku())))),
                eq(GetCartService.TIME_FOR_FACTS));
        order.verify(manager).getTransaction(any());
        order.verify(carts).lockLive(LAN);
        order.verify(checkouts).find(good().key(), DELIVERY);
        order.verify(checkouts).start(cart, DELIVERY, Map.of(tea.storeId(), QUOTE));
        order.verify(manager).commit(any());
    }

    @Test
    @DisplayName("another user than the page's: refused before anything is read")
    void otherUser() {
        StartCheckoutCmd cmd = new StartCheckoutCmd(good().key(), CustomerId.newCustomerId(), digest(), DELIVERY, good().quotes());
        refused(Refusal.SIGNED_IN_USER_CHANGED, service, cmd);
        verifyNoInteractions(manager, carts, checkouts);
    }

    @Test
    @DisplayName("1 before 2 and 3: a stored checkout is answered although checkouts are off, the cart is locked and the rest is wrong")
    void repeated() {
        beingOrdered();
        when(checkouts.find(any(), any())).thenReturn(found(Status.REJECTED, false));
        StartedCheckout answer = service(false).start(bad());
        assertThat(answer.repeated()).isTrue();
        assertThat(answer.state().status()).isEqualTo(Status.REJECTED);
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("1 before 2: other delivery data while it is open")
    void otherDelivery() {
        beingOrdered();
        when(checkouts.find(any(), any())).thenReturn(found(Status.PLACING, true));
        refused(Refusal.CHECKOUT_CONTENT_CHANGED, service(false), good());
    }

    @Test
    @DisplayName("2 before 3 and 4: switched off")
    void off() {
        beingOrdered();
        refused(Refusal.CHECKOUT_NOT_OPEN, service(false), bad());
        when(carts.findOpen(LAN)).thenReturn(Optional.of(new OpenCart(cart, true, true)));
        refused(Refusal.CHECKOUT_NOT_OPEN, service(false), good());
        verify(carts, never()).closeIfOverdue(any());
    }

    @Test
    @DisplayName("3 before 4: the cart is being ordered, whichever cart and version is sent")
    void beingOrderedBefore4() {
        beingOrdered();
        refused(Refusal.CHECKOUT_IN_PROGRESS, service, bad());
    }

    @Test
    @DisplayName("4 before 5: no cart, another one, another version")
    void changed() {
        refused(Refusal.CART_CHANGED, service, bad());
        refused(Refusal.CART_CHANGED, service, cmd(cart.getId(), 2, null, StoreId.newStoreId()));
        when(carts.findOpen(LAN)).thenReturn(Optional.empty());
        refused(Refusal.CART_CHANGED, service, bad());
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("4 before 5: an overdue cart is closed, and that is committed")
    void overdue() {
        when(carts.findOpen(LAN)).thenReturn(Optional.of(new OpenCart(cart, true, true)));
        refused(Refusal.CART_CHANGED, service, cmd(cart.getId(), 1, null, StoreId.newStoreId()));
        verify(carts).closeIfOverdue(cart.getId());
        verify(manager).commit(any());
        verify(manager, never()).rollback(any());
    }

    @Test
    @DisplayName("5 before 6: a store without a quote, one too many, or a cart without lines; nobody is asked")
    void quotes() {
        when(client.cartFactsOf(any(), any())).thenReturn(facts("1000", 0));
        for (StartCheckoutCmd cmd : List.of(cmd(cart.getId(), 1, null, StoreId.newStoreId()),
                cmd(cart.getId(), 1, null, tea.storeId(), StoreId.newStoreId()))) {
            assertThatThrownBy(() -> service.start(cmd)).isInstanceOf(QuotesDoNotMatchException.class);
        }
        Cart empty = Cart.empty(LAN);
        when(carts.findOpen(LAN)).thenReturn(Optional.of(new OpenCart(empty, false, false)));
        assertThatThrownBy(() -> service.start(cmd(empty.getId(), 0, null, tea.storeId()))).isInstanceOf(QuotesDoNotMatchException.class);
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("6 before 7 and 8: sold out, although the price is not known, or is another one")
    void blocked() {
        for (String price : new String[]{null, "2000"}) {
            when(client.cartFactsOf(any(), any())).thenReturn(facts(price, 1));
            refused(Refusal.CHECKOUT_BLOCKED, service, good());
        }
    }

    @Test
    @DisplayName("7 before 8: the price is not known, whatever digest is sent")
    void priceUnknown() {
        when(client.cartFactsOf(any(), any())).thenReturn(facts(null, 99));
        refused(Refusal.PRICE_UNKNOWN, service, good());
        refused(Refusal.PRICE_UNKNOWN, service, cmd(cart.getId(), 1, null, tea.storeId()));
    }

    @Test
    @DisplayName("8: another digest, or none")
    void pricesChanged() {
        refused(Refusal.PRICES_CHANGED, service, cmd(cart.getId(), 1, null, tea.storeId()));
        when(client.cartFactsOf(any(), any())).thenReturn(facts("1001", 99));
        refused(Refusal.PRICES_CHANGED, service, good());
        verify(manager, times(2)).commit(any());
    }

    @Test
    @DisplayName("unknown stock does not stop it")
    void stockUnknown() {
        when(client.cartFactsOf(any(), any())).thenReturn(new CartFacts(facts("1000", 1).stores(), Map.of()));
        assertThat(service.start(good()).repeated()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("another press was faster: its checkout is found after the lock, also when its cart has ended")
    void fasterPress(boolean cartEnded) {
        beingOrdered();
        when(carts.findOpen(LAN)).thenReturn(Optional.of(new OpenCart(cart, false, false)));
        if (cartEnded) {
            when(carts.lockLive(LAN)).thenReturn(Optional.empty());
        }
        when(checkouts.find(any(), any())).thenReturn(Optional.empty(), found(cartEnded ? Status.PLACED : Status.PLACING, false));
        assertThat(service.start(good()).repeated()).isTrue();
        verify(checkouts, never()).start(any(), any(), any());

        when(checkouts.find(any(), any())).thenReturn(Optional.empty(), found(Status.PLACING, true));
        refused(Refusal.CHECKOUT_CONTENT_CHANGED, service, good());
    }

    @Test
    @DisplayName("the cart changed, ended or is being ordered while the services were asked")
    void changedMeanwhile() {
        when(carts.lockLive(LAN)).thenReturn(Optional.of(new Cart(cart.getId(), LAN, CartStatus.ACTIVE, 2, cart.getLines())));
        refused(Refusal.CART_CHANGED, service, good());
        when(carts.lockLive(LAN)).thenReturn(Optional.of(new Cart(cart.getId(), LAN, CartStatus.CHECKING_OUT, 2, cart.getLines())));
        refused(Refusal.CHECKOUT_IN_PROGRESS, service, good());
        clearInvocations(manager);
        when(carts.lockLive(LAN)).thenReturn(Optional.empty());
        refused(Refusal.CART_CHANGED, service, good());
        verify(manager, times(2)).commit(any()); // lockLive may have closed it
    }
}
