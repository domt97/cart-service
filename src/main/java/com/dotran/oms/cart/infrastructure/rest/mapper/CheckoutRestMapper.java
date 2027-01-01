package com.dotran.oms.cart.infrastructure.rest.mapper;

import com.dotran.oms.cart.application.command.StartCheckoutCmd;
import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.cart.application.dto.StartedCheckout;
import com.dotran.oms.cart.domain.exception.InvalidFieldException;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Placed;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Rejected;
import com.dotran.oms.cart.domain.model.Delivery;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.cart.infrastructure.rest.dto.CheckoutResponse;
import com.dotran.oms.cart.infrastructure.rest.dto.StartCheckoutRequest;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.dotran.oms.cart.infrastructure.rest.mapper.CartRestMapper.check;

/** As {@link CartRestMapper}: every wrong value is reported in one answer, by its rule and never by its value. */
@UtilityClass
public class CheckoutRestMapper {

    private static final StartCheckoutRequest.Delivery NO_DELIVERY = new StartCheckoutRequest.Delivery(null, null, null);
    private static final StartCheckoutRequest.Address NO_ADDRESS = new StartCheckoutRequest.Address(null, null, null, null, null, null, null);
    /** Stands in for a wrong address, so that the other fields are still checked. */
    private static final Delivery.Address ANY_ADDRESS = new Delivery.Address("-", null, null, null, "-", "VN", null);

    public static StartCheckoutCmd toCommand(CustomerId customerId, String expectedUser, StartCheckoutRequest request) {
        List<String> errors = new ArrayList<>();
        CustomerId expected = check(errors, () -> CartRestMapper.expectedUser(expectedUser));
        UUID cart = check(errors, () -> CartRestMapper.uuid("cartId", request.cartId()));
        Long version = check(errors, () -> CartRestMapper.version(request.version()));
        Delivery delivery = delivery(errors, request.delivery() == null ? NO_DELIVERY : request.delivery());
        Map<StoreId, UUID> quotes = check(errors, () -> quotes(request.quotes()));
        CartRestMapper.refuseIfAny(errors);
        return new StartCheckoutCmd(new CheckoutKey(customerId, CartId.of(cart), version), expected, request.pricesDigest(), delivery, quotes);
    }

    private static Delivery delivery(List<String> errors, StartCheckoutRequest.Delivery typed) {
        StartCheckoutRequest.Address to = typed.address() == null ? NO_ADDRESS : typed.address();
        Delivery.Address address = check(errors, () -> new Delivery.Address(to.line1(), to.line2(), to.ward(), to.district(), to.city(),
                to.country(), to.postalCode()));
        return check(errors, () -> new Delivery(address == null ? ANY_ADDRESS : address, typed.recipientName(), typed.phone()));
    }

    private static Map<StoreId, UUID> quotes(List<StartCheckoutRequest.Quote> sent) {
        if (sent == null || sent.isEmpty() || sent.size() > Cart.MAX_STORES) {
            throw new InvalidFieldException("quotes must have 1 to " + Cart.MAX_STORES + " entries");
        }
        Map<StoreId, UUID> quotes = new HashMap<>();
        for (StartCheckoutRequest.Quote quote : sent) {
            if (quote == null) {
                throw new InvalidFieldException("Each entry of quotes must have a storeId and a quoteId");
            }
            StoreId store = StoreId.of(CartRestMapper.uuid("quotes.storeId", quote.storeId()));
            if (quotes.put(store, CartRestMapper.uuid("quotes.quoteId", quote.quoteId())) != null) {
                throw new InvalidFieldException("quotes must name each store once");
            }
        }
        return quotes;
    }

    public static CheckoutResponse toResponse(CustomerId customerId, StartedCheckout started) {
        return toResponse(customerId, started.state(), started.repeated());
    }

    /** @param state null without a checkout */
    public static CheckoutResponse toResponse(CustomerId customerId, CheckoutState state) {
        return state == null ? new CheckoutResponse(customerId.getValue(), null, null, null, List.of(), List.of(), null)
                : toResponse(customerId, state, null);
    }

    private static CheckoutResponse toResponse(CustomerId customerId, CheckoutState state, Boolean repeated) {
        List<PlacedOrder> orders = state.outcome() instanceof Placed placed ? placed.orders() : List.of();
        List<RejectionReason> reasons = state.outcome() instanceof Rejected rejected ? rejected.reasons() : List.of();
        return new CheckoutResponse(customerId.getValue(), state.cartId().getValue(), state.version(), state.status(),
                orders.stream().map(CheckoutRestMapper::order).toList(), reasons.stream().map(CheckoutRestMapper::reason).toList(), repeated);
    }

    private static CheckoutResponse.Order order(PlacedOrder order) {
        return new CheckoutResponse.Order(order.orderId().getValue(), order.merchantId().getValue(), order.storeId().getValue(),
                order.orderNumber());
    }

    private static CheckoutResponse.Reason reason(RejectionReason reason) {
        RejectionReason.DeliveryFee fee = reason.deliveryFee();
        return new CheckoutResponse.Reason(reason.storeId() == null ? null : reason.storeId().getValue(),
                reason.sku() == null ? null : reason.sku().value(), reason.code(),
                fee == null ? null : new CheckoutResponse.Fee(CartPageMapper.plain(fee.amount()), fee.currency()));
    }
}
