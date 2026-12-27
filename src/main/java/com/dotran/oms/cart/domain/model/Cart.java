package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import lombok.Getter;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A customer's live cart (BR-CRT-01, 02, 07). Each method changes the lines and answers the change, or empty when nothing
 * changed; every change raises the version by one. While an order is being placed from it each method refuses before it looks at
 * anything else, also when it would change nothing (BR-CRT-04).
 */
@Getter
public class Cart {

    public static final int MAX_LINES = 100;
    public static final int MAX_STORES = 10;

    private final CartId id;
    private final CustomerId customerId;
    private final CartStatus status;
    private long version;
    /** In the order they were added. */
    private final List<CartLine> lines;

    public Cart(CartId id, CustomerId customerId, CartStatus status, long version, List<CartLine> lines) {
        this.id = id;
        this.customerId = customerId;
        this.status = status;
        this.version = version;
        this.lines = new ArrayList<>(lines);
    }

    public static Cart empty(CustomerId customerId) {
        return new Cart(CartId.newCartId(), customerId, CartStatus.ACTIVE, 0, List.of());
    }

    public List<CartLine> getLines() {
        return List.copyOf(lines);
    }

    /**
     * Raises the quantity of an item that is in the cart, to 99 at most, or adds a line; saves how the item looks now. A
     * code that has moved to another product is another item: its line takes the new product and only the new quantity, and loses
     * the note, which was about the old one.
     *
     * @throws CartRefusedException for a line or a store too many (BR-CRT-07); nothing is changed then
     */
    public Optional<CartChange> add(Item item, Quantity quantity, ItemSnapshot snapshot) {
        checkNotBeingOrdered();
        Optional<CartLine> existing = lineOf(item);
        if (existing.isEmpty()) {
            checkRoomFor(item.storeId());
            CartLine line = new CartLine(UUID.randomUUID(), item, quantity, snapshot, null);
            lines.add(line);
            return changed(new CartChange.LineAdded(line));
        }
        CartLine old = existing.get();
        return replace(old, old.item().equals(item)
                ? new CartLine(old.id(), item, old.quantity().plus(quantity), snapshot, old.note())
                : new CartLine(old.id(), item, quantity, snapshot, null));
    }

    /** @throws CartRefusedException when the cart has no such line */
    public Optional<CartChange> setQuantity(UUID lineId, Quantity quantity, NoteChange note) {
        checkNotBeingOrdered();
        CartLine old = line(lineId).orElseThrow(() -> new CartRefusedException(Refusal.LINE_NOT_FOUND));
        return replace(old, new CartLine(old.id(), old.item(), quantity, old.snapshot(), note.appliedTo(old.note())));
    }

    /** Nothing when the line has gone already. */
    public Optional<CartChange> remove(UUID lineId) {
        checkNotBeingOrdered();
        return lines.removeIf(line -> line.id().equals(lineId))
                ? changed(new CartChange.LineRemoved(lineId)) : Optional.empty();
    }

    /**
     * Removes every line of the cart the page shows; nothing when there is none.
     *
     * @throws CartRefusedException when this is another cart or version, so no line is removed that the page did not show
     */
    public Optional<CartChange> clear(CartId shown, long shownVersion) {
        checkNotBeingOrdered();
        if (lines.isEmpty()) {
            return Optional.empty();
        }
        checkIsShown(shown, shownVersion);
        lines.clear();
        return changed(new CartChange.AllLinesRemoved());
    }

    /** @throws CartRefusedException when it is being ordered already, or is not the cart and version the page shows */
    public void checkCanBeOrdered(CartId shown, long shownVersion) {
        checkNotBeingOrdered();
        checkIsShown(shown, shownVersion);
    }

    public Optional<CartLine> line(UUID lineId) {
        return lines.stream().filter(line -> line.id().equals(lineId)).findFirst();
    }

    /** The line with this item's store and code. */
    public Optional<CartLine> lineOf(Item item) {
        return lines.stream().filter(line -> line.item().hasCodeOf(item)).findFirst();
    }

    private void checkNotBeingOrdered() {
        if (status == CartStatus.CHECKING_OUT) {
            throw new CartRefusedException(Refusal.CHECKOUT_IN_PROGRESS);
        }
    }

    private void checkIsShown(CartId shown, long shownVersion) {
        if (!id.equals(shown) || version != shownVersion) {
            throw new CartRefusedException(Refusal.CART_CHANGED);
        }
    }

    private void checkRoomFor(StoreId store) {
        if (lines.size() >= MAX_LINES) {
            throw new CartRefusedException(Refusal.CART_FULL);
        }
        List<StoreId> stores = lines.stream().map(line -> line.item().storeId()).distinct().toList();
        if (stores.size() >= MAX_STORES && !stores.contains(store)) {
            throw new CartRefusedException(Refusal.CART_STORES_FULL);
        }
    }

    private Optional<CartChange> replace(CartLine old, CartLine line) {
        if (old.equals(line)) {
            return Optional.empty();
        }
        lines.set(lines.indexOf(old), line);
        return changed(new CartChange.LineUpdated(line));
    }

    private Optional<CartChange> changed(CartChange change) {
        version++;
        return Optional.of(change);
    }
}
