package com.dotran.oms.cart.infrastructure.rest.api;

import com.dotran.oms.cart.application.usecase.AddLineUseCase;
import com.dotran.oms.cart.application.usecase.ClearCartUseCase;
import com.dotran.oms.cart.application.usecase.GetCartSummaryUseCase;
import com.dotran.oms.cart.application.usecase.GetCartUseCase;
import com.dotran.oms.cart.application.usecase.RemoveLineUseCase;
import com.dotran.oms.cart.application.usecase.SetQuantityUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.rest.dto.AddLineRequest;
import com.dotran.oms.cart.infrastructure.rest.dto.CartResponse;
import com.dotran.oms.cart.infrastructure.rest.dto.CartSummaryResponse;
import com.dotran.oms.cart.infrastructure.rest.dto.ChangedLineResponse;
import com.dotran.oms.cart.infrastructure.rest.dto.ClearCartRequest;
import com.dotran.oms.cart.infrastructure.rest.dto.SetQuantityRequest;
import com.dotran.oms.cart.infrastructure.rest.mapper.CartPageMapper;
import com.dotran.oms.cart.infrastructure.rest.mapper.CartRestMapper;
import com.dotran.oms.cart.infrastructure.security.CurrentCustomer;
import com.dotran.oms.cart.infrastructure.security.SecurityConfig;
import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.CustomerId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in customer's own cart. The answers and their order: oms-workspace {@code integration.md}. */
@WebAdapter
@RestController
@RequestMapping("/v1/cart/me")
@RequiredArgsConstructor
@Tag(name = "Cart")
@SecurityRequirement(name = SecurityConfig.BEARER)
public class CartController {

    // Neither header is required here: the mapper reports them together with the wrong fields.
    /** The user the page was loaded for. */
    static final String EXPECTED_USER = "X-Expected-User";
    /** One per press of "Add". */
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final GetCartUseCase getCart;
    private final GetCartSummaryUseCase getSummary;
    private final AddLineUseCase addLine;
    private final SetQuantityUseCase setQuantity;
    private final RemoveLineUseCase removeLine;
    private final ClearCartUseCase clearCart;
    private final CartMetrics metrics;

    @GetMapping
    @Operation(summary = "My cart, with current prices and what is wrong with it", description = "Without a cart it has no "
            + "stores; closedCart says when one was closed after 7 days. "
            + "status CHECKING_OUT: an order is being placed, no change is possible. Flags never seen before: go by blocked")
    public CartResponse get(@CurrentCustomer CustomerId customerId) {
        return CartPageMapper.toResponse(getCart.get(customerId));
    }

    @GetMapping("/summary")
    @Operation(summary = "How much is in my cart", description = "Without a cart the counts are 0")
    public CartSummaryResponse summary(@CurrentCustomer CustomerId customerId) {
        return CartRestMapper.toResponse(getSummary.get(customerId));
    }

    @PostMapping("/lines")
    @Operation(summary = "Add an item", description = "The same Idempotency-Key and content again adds nothing. "
            + "404 ITEM_NOT_FOUND; 409 CHECKOUT_IN_PROGRESS, CART_FULL, CART_STORES_FULL, "
            + "IDEMPOTENCY_KEY_REUSED or SIGNED_IN_USER_CHANGED; "
            + "503 STORE_UNAVAILABLE (nothing written)")
    public ChangedLineResponse add(@CurrentCustomer CustomerId customerId,
                                   @RequestHeader(name = EXPECTED_USER, required = false) String expectedUser,
                                   @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
                                   @RequestBody AddLineRequest request) {
        try {
            ChangedLineResponse response = CartRestMapper.toResponse(
                    addLine.add(CartRestMapper.toCommand(customerId, expectedUser, idempotencyKey, request)));
            metrics.added();
            return response;
        } catch (CartRefusedException e) {
            metrics.addRefused(e.getRefusal());
            throw e;
        }
    }

    @PutMapping("/lines/{lineId}")
    @Operation(summary = "Set the quantity of a line, and its note", description = "Without note it stays as it is; null or blank "
            + "removes it. 404 LINE_NOT_FOUND; 409 CHECKOUT_IN_PROGRESS or SIGNED_IN_USER_CHANGED")
    public ChangedLineResponse setQuantity(@CurrentCustomer CustomerId customerId,
                                           @RequestHeader(name = EXPECTED_USER, required = false) String expectedUser,
                                           @PathVariable String lineId, @RequestBody SetQuantityRequest request) {
        return CartRestMapper.toResponse(
                setQuantity.set(CartRestMapper.toCommand(customerId, expectedUser, lineId, request)));
    }

    @DeleteMapping("/lines/{lineId}")
    @Operation(summary = "Remove a line", description = "200 also when it has gone; 409 CHECKOUT_IN_PROGRESS "
            + "or SIGNED_IN_USER_CHANGED")
    public CartSummaryResponse remove(@CurrentCustomer CustomerId customerId,
                                      @RequestHeader(name = EXPECTED_USER, required = false) String expectedUser,
                                      @PathVariable String lineId) {
        return CartRestMapper.toResponse(removeLine.remove(CartRestMapper.toCommand(customerId, expectedUser, lineId)));
    }

    @PostMapping("/clear")
    @Operation(summary = "Empty the cart the page shows", description = "200 also when it is empty already; "
            + "409 CHECKOUT_IN_PROGRESS, CART_CHANGED (nothing removed) or SIGNED_IN_USER_CHANGED")
    public CartSummaryResponse clear(@CurrentCustomer CustomerId customerId,
                                     @RequestHeader(name = EXPECTED_USER, required = false) String expectedUser,
                                     @RequestBody ClearCartRequest request) {
        return CartRestMapper.toResponse(clearCart.clear(CartRestMapper.toCommand(customerId, expectedUser, request)));
    }
}
