package com.dotran.oms.cart.infrastructure.rest.api;

import com.dotran.oms.cart.application.dto.StartedCheckout;
import com.dotran.oms.cart.application.usecase.GetCheckoutUseCase;
import com.dotran.oms.cart.application.usecase.StartCheckoutUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.rest.dto.CheckoutResponse;
import com.dotran.oms.cart.infrastructure.rest.dto.StartCheckoutRequest;
import com.dotran.oms.cart.infrastructure.rest.mapper.CheckoutRestMapper;
import com.dotran.oms.cart.infrastructure.security.CurrentCustomer;
import com.dotran.oms.cart.infrastructure.security.SecurityConfig;
import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.CustomerId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Ordering the signed-in customer's cart. The answers and their order: oms-workspace {@code integration.md}. */
@WebAdapter
@RestController
@RequestMapping(CheckoutController.PATH)
@RequiredArgsConstructor
@Tag(name = "Checkout")
@SecurityRequirement(name = SecurityConfig.BEARER)
public class CheckoutController {

    /** RequestGuardFilter allows a larger body on it. */
    public static final String PATH = "/v1/cart/me/checkout";

    private final StartCheckoutUseCase startCheckout;
    private final GetCheckoutUseCase getCheckout;
    private final CartMetrics metrics;

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Order the cart the page shows", description = "The same cart and version again starts nothing and answers the "
            + "first request (repeated). The outcome comes later: read GET. "
            + "409 CHECKOUT_CONTENT_CHANGED, CHECKOUT_IN_PROGRESS, CART_CHANGED, CHECKOUT_BLOCKED, PRICES_CHANGED or SIGNED_IN_USER_CHANGED; "
            + "503 CHECKOUT_NOT_OPEN or PRICE_UNKNOWN (nothing ordered)")
    public CheckoutResponse start(@CurrentCustomer CustomerId customerId,
                                  @RequestHeader(name = CartController.EXPECTED_USER, required = false) String expectedUser,
                                  @RequestBody StartCheckoutRequest request) {
        try {
            StartedCheckout started = startCheckout.start(CheckoutRestMapper.toCommand(customerId, expectedUser, request));
            metrics.checkoutAnswered(started.repeated());
            return CheckoutRestMapper.toResponse(customerId, started);
        } catch (CartRefusedException e) {
            metrics.checkoutRefused(e.getRefusal());
            throw e;
        }
    }

    @GetMapping
    @Operation(summary = "My newest checkout", description = "status PLACING: read again until it is PLACED or REJECTED; status is null without a "
            + "checkout, or 30 days after its end. A reason never seen before: show a general text")
    public CheckoutResponse newest(@CurrentCustomer CustomerId customerId) {
        return CheckoutRestMapper.toResponse(customerId, getCheckout.newest(customerId).orElse(null));
    }
}
