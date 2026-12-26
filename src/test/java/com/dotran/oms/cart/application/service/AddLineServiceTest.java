package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.StoreFactsClient;
import com.dotran.oms.cart.application.command.AddLineCmd;
import com.dotran.oms.cart.domain.model.CartStatus;
import com.dotran.oms.cart.domain.model.StoreFacts;
import com.dotran.oms.cart.domain.model.StoreFacts.SkuFacts;
import com.dotran.oms.cart.application.repository.AddKeyRepository;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.dotran.oms.cart.support.TestItems.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The decisions of an add. That the SQL and the locks do what they say is shown by the integration tests. */
@DisplayName("Adding an item")
class AddLineServiceTest {

    private static final CustomerId LAN = CustomerId.newCustomerId();
    private final Item tea = item(StoreId.newStoreId(), "TEA");
    private final AddLineCmd cmd = new AddLineCmd(LAN, LAN, UUID.randomUUID(), tea, new Quantity(2));

    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CartRepository carts = mock(CartRepository.class);
    private final AddKeyRepository keys = mock(AddKeyRepository.class);
    private final StoreFactsClient stores = mock(StoreFactsClient.class);
    private final AddLineService service;

    AddLineServiceTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(keys.insertIfAbsent(any())).thenReturn(true);
        when(carts.insertIfNoneLive(any())).thenReturn(true);
        service = new AddLineService(new CartTransactions(manager), carts, keys, stores);
    }

    private SkuFacts sku(boolean found, UUID product, String price, String status, String productStatus) {
        return new SkuFacts(found, product, "Green tea", null, null, price == null ? null : new BigDecimal(price), "VND",
                status, productStatus);
    }

    private SkuFacts onSale() {
        return sku(true, tea.productId().getValue(), "120000", "ACTIVE", "ACTIVE");
    }

    private void storeAnswers(StoreFacts facts) {
        when(stores.factsOf(any(), any())).thenReturn(Optional.of(Map.of(tea.storeId(), facts)));
    }

    private void storeAnswers(SkuFacts sku) {
        storeAnswers(new StoreFacts(true, "Tea House", "ACTIVE", "VND", true, List.of(), Map.of("TEA", sku)));
    }

    private void refused(Refusal refusal) {
        assertThatThrownBy(() -> service.add(cmd)).isInstanceOfSatisfying(CartRefusedException.class,
                e -> assertThat(e.getRefusal()).isEqualTo(refusal));
        verify(carts, never()).save(any(), any());
    }

    @Test
    @DisplayName("another user than the page's: refused before anything is read")
    void otherUser() {
        AddLineCmd other = new AddLineCmd(LAN, CustomerId.newCustomerId(), cmd.idempotencyKey(), tea, cmd.quantity());
        assertThatThrownBy(() -> service.add(other)).hasMessage("SIGNED_IN_USER_CHANGED");
        verifyNoInteractions(carts, keys, stores);
    }

    @Test
    @DisplayName("a closed store or a suspended merchant does not stop an add: the cart page flags it")
    void notForSaleNow() {
        storeAnswers(new StoreFacts(true, "Tea House", "SUSPENDED", "VND", false, List.of("STORE_NOT_ACTIVE"),
                Map.of("TEA", onSale())));
        assertThat(service.add(cmd).line().quantity()).isEqualTo(new Quantity(2));
    }

    @Test
    @DisplayName("ITEM_NOT_FOUND: no such store, SKU or product, or not on sale")
    void notSold() {
        storeAnswers(new StoreFacts(false, null, null, null, null, List.of(), Map.of()));
        refused(Refusal.ITEM_NOT_FOUND);
        UUID product = tea.productId().getValue();
        for (SkuFacts sku : List.of(sku(false, null, null, null, null), sku(true, UUID.randomUUID(), "1", "ACTIVE", "ACTIVE"),
                sku(true, product, "1", "INACTIVE", "ACTIVE"), sku(true, product, "1", "ACTIVE", "DRAFT"))) {
            storeAnswers(sku);
            refused(Refusal.ITEM_NOT_FOUND);
        }
    }

    @Test
    @DisplayName("STORE_UNAVAILABLE: no answer, or one without the store, the SKU, a price or a name")
    void unknown() {
        when(stores.factsOf(any(), any())).thenReturn(Optional.empty());
        refused(Refusal.STORE_UNAVAILABLE);
        when(stores.factsOf(any(), any())).thenReturn(Optional.of(Map.of()));
        refused(Refusal.STORE_UNAVAILABLE);
        storeAnswers(new StoreFacts(true, "Tea House", "ACTIVE", "VND", true, List.of(), Map.of()));
        refused(Refusal.STORE_UNAVAILABLE);
        storeAnswers(sku(true, tea.productId().getValue(), null, "ACTIVE", "ACTIVE"));
        refused(Refusal.STORE_UNAVAILABLE);
        storeAnswers(new StoreFacts(true, null, "ACTIVE", "VND", true, List.of(), Map.of("TEA", onSale())));
        refused(Refusal.STORE_UNAVAILABLE);
    }

    @Test
    @DisplayName("a used key answers without asking stores-service: the cart as it is, or IDEMPOTENCY_KEY_REUSED")
    void repeated() {
        Cart cart = Cart.empty(LAN);
        when(keys.usedForSameAdd(cmd)).thenReturn(Optional.of(true));
        when(carts.findLive(LAN)).thenReturn(Optional.of(cart));
        assertThat(service.add(cmd).line()).as("the line has gone").isNull();
        when(carts.findLive(LAN)).thenReturn(Optional.empty());
        assertThat(service.add(cmd).cart().cartId()).isNull();

        when(keys.usedForSameAdd(cmd)).thenReturn(Optional.of(false));
        refused(Refusal.IDEMPOTENCY_KEY_REUSED);
        verifyNoInteractions(stores);
        verify(keys, never()).insertIfAbsent(any());
    }

    @Test
    @DisplayName("while an order is being placed: the item is looked at first; then refused and rolled back, so the key stays free")
    void beingOrdered() {
        when(carts.lockLive(LAN)).thenReturn(Optional.of(new Cart(CartId.newCartId(), LAN, CartStatus.CHECKING_OUT, 3, List.of())));
        when(stores.factsOf(any(), any())).thenReturn(Optional.empty());
        refused(Refusal.STORE_UNAVAILABLE);
        storeAnswers(onSale());
        clearInvocations(manager);
        refused(Refusal.CHECKOUT_IN_PROGRESS);
        verify(manager).rollback(any());
    }

    @Test
    @DisplayName("a lost race is tried once more, each time rolled back; then CART_BUSY")
    void lostRaces() {
        storeAnswers(onSale());
        when(carts.insertIfNoneLive(any())).thenReturn(false, true);
        assertThat(service.add(cmd).cart().itemCount()).isEqualTo(2);
        verify(manager, times(1)).rollback(any());

        clearInvocations(manager, carts);
        when(keys.insertIfAbsent(any())).thenReturn(false);
        refused(Refusal.CART_BUSY);
        verify(manager, times(2)).rollback(any());
    }
}
