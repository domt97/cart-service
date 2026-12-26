package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.CartFactsClient;
import com.dotran.oms.cart.application.dto.CartView;
import com.dotran.oms.cart.application.dto.ClosedCart;
import com.dotran.oms.cart.application.dto.OpenCart;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartFacts;
import com.dotran.oms.cart.domain.model.CartStatus;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static com.dotran.oms.cart.support.TestItems.item;
import static com.dotran.oms.cart.support.TestItems.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Opening the cart page")
class GetCartServiceTest {

    private static final CustomerId LAN = CustomerId.newCustomerId();
    private final Cart cart = Cart.empty(LAN);
    private final ClosedCart closed = new ClosedCart(cart.getId(), Instant.EPOCH, 3);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CartRepository carts = mock(CartRepository.class);
    private final CartFactsClient client = mock(CartFactsClient.class);
    private final GetCartService service = new GetCartService(new CartTransactions(manager), carts, client);

    GetCartServiceTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(client.cartFactsOf(any(), any())).thenReturn(CartFacts.UNKNOWN);
        when(carts.newestClosed(LAN)).thenReturn(Optional.of(closed));
    }

    @SafeVarargs
    private void active(Optional<OpenCart> first, Optional<OpenCart>... next) {
        when(carts.findOpen(LAN)).thenReturn(first, next);
    }

    private Optional<OpenCart> cart(boolean overdue, boolean stale) {
        return Optional.of(new OpenCart(cart, overdue, stale));
    }

    @Test
    @DisplayName("used within the hour: nothing is written; the services are asked once per store, after the commit")
    void fresh() {
        StoreId store = StoreId.newStoreId();
        var tea = item(store, "TEA");
        var milk = item(store, "MILK");
        var toy = item(StoreId.newStoreId(), "TOY");
        for (var each : List.of(tea, toy, milk)) {
            cart.add(each, new Quantity(1), priced("1"));
        }
        active(cart(false, false));
        CartView view = service.get(LAN);
        assertThat(view.summary().lineCount()).isEqualTo(3);
        assertThat(view.status()).isEqualTo(CartStatus.ACTIVE);
        assertThat(view.closedCart()).isNull();
        verify(carts, never()).noteActivity(any());
        InOrder order = inOrder(manager, client);
        order.verify(manager).commit(any());
        order.verify(client).cartFactsOf(eq(List.of(new StoreItems(tea.merchantId(), store, List.of(tea.sku(), milk.sku())),
                new StoreItems(toy.merchantId(), toy.storeId(), List.of(toy.sku())))), eq(GetCartService.TIME_FOR_FACTS));
    }

    @Test
    @DisplayName("an empty cart asks nobody and tells of no closed one")
    void empty() {
        active(cart(false, true));
        when(carts.noteActivity(cart.getId())).thenReturn(true);
        CartView view = service.get(LAN);
        assertThat(view.summary().cartId()).isEqualTo(cart.getId());
        assertThat(view.closedCart()).isNull();
        verifyNoInteractions(client);
    }

    @Test
    @DisplayName("the job closes the cart while its activity is noted: read again, shown as closed")
    void closedMeanwhile() {
        active(cart(false, true), Optional.empty());
        CartView view = service.get(LAN);
        assertThat(view.summary().cartId()).isNull();
        assertThat(view.status()).isNull();
        assertThat(view.closedCart()).isEqualTo(closed);
    }

    @Test
    @DisplayName("another device uses the overdue cart first: read again, shown as live")
    void usedMeanwhile() {
        active(cart(true, true), cart(false, false));
        assertThat(service.get(LAN).summary().cartId()).isEqualTo(cart.getId());
        verify(carts, never()).newestClosed(any());
    }

    @Test
    @DisplayName("a checkout starts while its activity is noted: read again, shown as being ordered")
    void orderedMeanwhile() {
        Cart ordered = new Cart(cart.getId(), LAN, CartStatus.CHECKING_OUT, 1, List.of());
        active(cart(false, true), Optional.of(new OpenCart(ordered, false, false)));
        CartView view = service.get(LAN);
        assertThat(view.status()).isEqualTo(CartStatus.CHECKING_OUT);
        assertThat(view.summary().cartId()).isEqualTo(cart.getId());
    }

    @Test
    @DisplayName("changed under both tries: CART_BUSY")
    void busy() {
        active(cart(true, true));
        assertThatThrownBy(() -> service.get(LAN)).hasMessage("CART_BUSY");
    }
}
