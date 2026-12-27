package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static com.dotran.oms.cart.support.TestItems.item;
import static com.dotran.oms.cart.support.TestItems.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Cart (BR-CRT-01, 02, 07)")
class CartTest {

    private static final ItemSnapshot SHOWN = priced("120000");
    private final StoreId store = StoreId.newStoreId();
    private final Cart cart = Cart.empty(CustomerId.newCustomerId());

    private static Quantity q(int value) {
        return new Quantity(value);
    }

    private static void refused(Refusal refusal, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CartRefusedException.class,
                e -> assertThat(e.getRefusal()).isEqualTo(refusal));
    }

    private void fill(int stores, int linesEach) {
        for (int s = 0; s < stores; s++) {
            StoreId each = StoreId.newStoreId();
            for (int l = 0; l < linesEach; l++) {
                cart.add(item(each, "S" + l), q(1), SHOWN);
            }
        }
    }

    @Test
    @DisplayName("a new item is a new line; the same item again raises its quantity, to 99 at most, and keeps the line's id")
    void merge() {
        Item tea = item(store, "TEA");
        assertThat(cart.add(tea, q(2), SHOWN)).get().isInstanceOf(CartChange.LineAdded.class);
        UUID id = cart.getLines().get(0).id();
        assertThat(cart.add(tea, q(95), SHOWN)).get().isInstanceOf(CartChange.LineUpdated.class);
        assertThat(cart.getLines()).singleElement().satisfies(line -> {
            assertThat(line.id()).isEqualTo(id);
            assertThat(line.quantity()).isEqualTo(q(97));
        });
        cart.add(tea, q(5), SHOWN);
        assertThat(cart.getLines().get(0).quantity().isMaximum()).isTrue();
        assertThat(cart.getVersion()).isEqualTo(3);
    }

    @Test
    @DisplayName("an add at 99 changes the cart only when the price or a name has changed")
    void addAtMaximum() {
        Item tea = item(store, "TEA");
        cart.add(tea, q(99), SHOWN);
        assertThat(cart.add(tea, q(1), priced("120000.00"))).as("the same price").isEmpty();
        assertThat(cart.getVersion()).isEqualTo(1);
        assertThat(cart.add(tea, q(1), priced("125000"))).isPresent();
        assertThat(cart.getVersion()).isEqualTo(2);
        assertThat(cart.getLines().get(0).snapshot()).isEqualTo(priced("125000"));
    }

    @Test
    @DisplayName("the same code in another store, or in other letters, is another item")
    void otherItems() {
        cart.add(item(store, "TEA"), q(1), SHOWN);
        cart.add(item(StoreId.newStoreId(), "TEA"), q(1), SHOWN);
        cart.add(item(store, "tea"), q(1), SHOWN);
        assertThat(cart.getLines()).hasSize(3);
    }

    @Test
    @DisplayName("a code that moved to another product: the line takes the product and only the new quantity, without the note")
    void movedCode() {
        Item tea = item(store, "A1");
        cart.add(tea, q(5), SHOWN);
        cart.setQuantity(cart.getLines().get(0).id(), q(5), NoteChange.to(new Note("green, please")));
        Item coffee = new Item(tea.merchantId(), store, ProductId.newProductId(), tea.sku());
        cart.add(coffee, q(1), SHOWN);
        assertThat(cart.getLines()).singleElement().satisfies(line -> {
            assertThat(line.item()).isEqualTo(coffee);
            assertThat(line.note()).as("it was about the tea").isNull();
            assertThat(line.quantity()).isEqualTo(q(1));
        });
    }

    @Test
    @DisplayName("a note is set, kept, changed and removed, each with one new version; the same note changes nothing")
    void notes() {
        Item tea = item(store, "TEA");
        cart.add(tea, q(1), SHOWN);
        UUID id = cart.getLines().get(0).id();
        Note fresh = new Note("only fresh ones");
        assertThat(cart.setQuantity(id, q(3), NoteChange.to(fresh))).isPresent();
        assertThat(cart.getVersion()).as("quantity and note together").isEqualTo(2);
        assertThat(cart.setQuantity(id, q(3), NoteChange.KEEP)).isEmpty();
        assertThat(cart.setQuantity(id, q(3), NoteChange.to(new Note("only fresh ones")))).isEmpty();
        cart.setQuantity(id, q(4), NoteChange.KEEP);
        cart.add(tea, q(1), priced("125000"));
        assertThat(cart.getLines().get(0).note()).as("a new quantity and an add keep it").isEqualTo(fresh);
        assertThat(cart.getVersion()).isEqualTo(4);
        assertThat(cart.setQuantity(id, q(5), NoteChange.to(null))).isPresent();
        assertThat(cart.getLines().get(0).note()).isNull();
        assertThat(cart.setQuantity(id, q(5), NoteChange.to(null))).isEmpty();
        assertThat(cart.getVersion()).isEqualTo(5);
    }

    @Test
    @DisplayName("item 101 is refused before store 11; an item that is in the full cart can still be raised")
    void fullCart() {
        fill(9, 10);
        StoreId tenth = StoreId.newStoreId();
        Item last = item(tenth, "S9");
        for (int l = 0; l < 9; l++) {
            cart.add(item(tenth, "S" + l), q(1), SHOWN);
        }
        cart.add(last, q(1), SHOWN);
        assertThat(cart.getLines()).hasSize(100);
        refused(Refusal.CART_FULL, () -> cart.add(item(StoreId.newStoreId(), "NEW"), q(1), SHOWN));
        refused(Refusal.CART_FULL, () -> cart.add(item(tenth, "NEW"), q(1), SHOWN));
        assertThat(cart.getVersion()).isEqualTo(100);
        assertThat(cart.add(last, q(1), SHOWN)).isPresent();
    }

    @Test
    @DisplayName("store 11 is refused; another item of the ten stores is not")
    void fullStores() {
        cart.add(item(store, "TEA"), q(1), SHOWN);
        fill(9, 1);
        refused(Refusal.CART_STORES_FULL, () -> cart.add(item(StoreId.newStoreId(), "TEA"), q(1), SHOWN));
        assertThat(cart.add(item(store, "MILK"), q(1), SHOWN)).isPresent();
    }

    @Test
    @DisplayName("setting the same quantity or removing a line that has gone changes nothing")
    void noChange() {
        cart.add(item(store, "TEA"), q(2), SHOWN);
        UUID id = cart.getLines().get(0).id();
        assertThat(cart.setQuantity(id, q(2), NoteChange.KEEP)).isEmpty();
        assertThat(cart.setQuantity(id, q(7), NoteChange.KEEP)).isPresent();
        assertThat(cart.remove(UUID.randomUUID())).isEmpty();
        assertThat(cart.remove(id)).contains(new CartChange.LineRemoved(id));
        assertThat(cart.remove(id)).isEmpty();
        assertThat(cart.getVersion()).isEqualTo(3);
        refused(Refusal.LINE_NOT_FOUND, () -> cart.setQuantity(id, q(1), NoteChange.KEEP));
    }

    @Test
    @DisplayName("while an order is being placed every change is refused, before anything else is looked at")
    void beingOrdered() {
        Item tea = item(store, "TEA");
        CartLine line = new CartLine(UUID.randomUUID(), tea, q(2), SHOWN, null);
        Cart ordered = new Cart(CartId.newCartId(), cart.getCustomerId(), CartStatus.CHECKING_OUT, 7, List.of(line));
        for (ThrowingCallable call : List.<ThrowingCallable>of(() -> ordered.add(tea, q(1), SHOWN),
                () -> ordered.setQuantity(line.id(), q(2), NoteChange.KEEP), () -> ordered.setQuantity(UUID.randomUUID(), q(1), NoteChange.KEEP),
                () -> ordered.remove(line.id()), () -> ordered.remove(UUID.randomUUID()),
                () -> ordered.clear(ordered.getId(), 7), () -> ordered.clear(CartId.newCartId(), 1))) {
            refused(Refusal.CHECKOUT_IN_PROGRESS, call);
        }
        assertThat(ordered.getLines()).containsExactly(line);
        assertThat(ordered.getVersion()).isEqualTo(7);
    }

    @Test
    @DisplayName("only the cart and version the page shows can be ordered; one that is being ordered says so, whatever is asked for")
    void canBeOrdered() {
        cart.add(item(store, "TEA"), q(1), SHOWN);
        cart.checkCanBeOrdered(cart.getId(), 1);
        refused(Refusal.CART_CHANGED, () -> cart.checkCanBeOrdered(cart.getId(), 0));
        refused(Refusal.CART_CHANGED, () -> cart.checkCanBeOrdered(CartId.newCartId(), 1));
        Cart ordered = new Cart(cart.getId(), cart.getCustomerId(), CartStatus.CHECKING_OUT, 1, cart.getLines());
        refused(Refusal.CHECKOUT_IN_PROGRESS, () -> ordered.checkCanBeOrdered(cart.getId(), 1));
        refused(Refusal.CHECKOUT_IN_PROGRESS, () -> ordered.checkCanBeOrdered(CartId.newCartId(), 0));
    }

    @Test
    @DisplayName("clear removes only what the page showed: another cart or version is refused, an empty cart is fine")
    void clear() {
        assertThat(cart.clear(CartId.newCartId(), 9)).isEmpty();
        cart.add(item(store, "TEA"), q(2), SHOWN);
        refused(Refusal.CART_CHANGED, () -> cart.clear(cart.getId(), 0));
        refused(Refusal.CART_CHANGED, () -> cart.clear(CartId.newCartId(), 1));
        assertThat(cart.getLines()).hasSize(1);
        assertThat(cart.clear(cart.getId(), 1)).isPresent();
        assertThat(cart.getLines()).isEmpty();
        assertThat(cart.getVersion()).isEqualTo(2);
    }
}
