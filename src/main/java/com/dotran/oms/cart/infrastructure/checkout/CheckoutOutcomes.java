package com.dotran.oms.cart.infrastructure.checkout;

import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase.Result;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Rejected;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics.Via;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Applies what order-service said and tells about it, whichever way it came. Logs ids, codes of the result and counts only. */
@Slf4j
@Component
@RequiredArgsConstructor
public class CheckoutOutcomes {

    private final ApplyCheckoutOutcomeUseCase useCase;
    private final CartMetrics metrics;

    public Result apply(CheckoutKey key, CheckoutOutcomeReader.Read read, Via via) {
        Result result = useCase.apply(key, read.outcome());
        tell(key, read.outcome(), read.dropped(), result, via);
        return result;
    }

    /** For an outcome that was applied already. */
    public void tell(CheckoutKey key, CheckoutOutcome outcome, int dropped, Result result, Via via) {
        metrics.checkoutOutcome(result, via);
        UUID cartId = key.cartId().getValue();
        UUID checkoutId = outcome.checkoutId();
        switch (result) {
            case CONTRADICTION -> log.error("Checkout outcome {}: orders may exist for an open cart, or none for an ordered one. "
                    + "cartId={} cartVersion={} checkoutId={} via={}", result, cartId, key.cartVersion(), checkoutId, via);
            case UNKNOWN -> log.warn("Checkout outcome {}: no such checkout. cartId={} cartVersion={} checkoutId={} via={}",
                    result, cartId, key.cartVersion(), checkoutId, via);
            default -> log.info("Checkout outcome {}: cartId={} cartVersion={} checkoutId={} via={}", result, cartId,
                    key.cartVersion(), checkoutId, via);
        }
        if (result == Result.REJECTED && outcome instanceof Rejected rejected) {
            tellUnclearReasons(cartId, (int) rejected.reasons().stream().filter(reason -> !reason.isKnown()).count(), dropped);
        }
    }

    private void tellUnclearReasons(UUID cartId, int unknownCodes, int dropped) {
        if (unknownCodes + dropped > 0) {
            metrics.unclearReasons(unknownCodes, dropped);
            log.warn("Checkout reasons not fully understood: cartId={} unknownCodes={} droppedDetails={}", cartId, unknownCodes, dropped);
        }
    }

    /** order-service holds other content under this key, so it says nothing about how that checkout ends. */
    public void contentMismatch(CheckoutKey key, Via via) {
        metrics.contentMismatch(via);
        log.warn("CONTENT_MISMATCH is no outcome, the cart stays as it is: cartId={} cartVersion={} via={}",
                key.cartId().getValue(), key.cartVersion(), via);
    }
}
