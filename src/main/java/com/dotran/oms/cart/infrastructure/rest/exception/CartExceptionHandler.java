package com.dotran.oms.cart.infrastructure.rest.exception;

import com.dotran.oms.cart.application.usecase.StartCheckoutUseCase.QuotesDoNotMatchException;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.infrastructure.logging.Redacted;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.persistence.DatabaseFailures;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;

import java.time.Instant;
import java.util.List;

/**
 * oms-core's handler with this service's errors, and logs that never carry an exception message: one can quote a
 * body or a row. It replaces oms-core's own bean, which the component scan leaves out (CartServiceApplication).
 * The answers made here have a fixed text; a refusal (4xx) is one line without a stack trace: INFO, but WARN for a 403, a token
 * whose user is not a UUID (the identity provider is set up wrongly). oms-core's {@code NotFoundException},
 * {@code ValidationException} and {@code BusinessException} would answer and log their message: do not use them, a refusal is a {@code Refusal}.
 * Framework errors (404 for an unknown path, 405, 406 ...) have the status name as code.
 */
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class CartExceptionHandler extends GlobalExceptionHandler {

    static final String VALIDATION_FAILED = "VALIDATION_FAILED";

    private final CartMetrics metrics;

    /** Busy or not reachable: 503. A write may have been saved; repeating the call is safe. Anything else is a fault: 500. */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ErrorResponse> database(RuntimeException ex, HttpServletRequest request) {
        if (!DatabaseFailures.isBusy(ex)) {
            return ResponseEntity.internalServerError().body(handleUnexpected(ex, request));
        }
        log.warn("Database busy", Redacted.of(ex));
        return refused(Refusal.CART_BUSY, request);
    }

    @ExceptionHandler(CartRefusedException.class)
    public ResponseEntity<ErrorResponse> refused(CartRefusedException ex, HttpServletRequest request) {
        log.info("Refused: {}", ex.getRefusal());
        return refused(ex.getRefusal(), request);
    }

    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ErrorResponse> invalid(InvalidRequestException ex, HttpServletRequest request) {
        log.info("Refused: {}", VALIDATION_FAILED);
        return ResponseEntity.badRequest().body(error(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, "Validation failed",
                ex.getErrors(), request.getRequestURI()));
    }

    @ExceptionHandler(QuotesDoNotMatchException.class)
    public ResponseEntity<ErrorResponse> quotes(HttpServletRequest request) {
        return invalid(new InvalidRequestException(List.of("quotes must name exactly the stores of the cart")), request);
    }

    private ResponseEntity<ErrorResponse> refused(Refusal refusal, HttpServletRequest request) {
        HttpStatus status = statusOf(refusal);
        if (refusal == Refusal.CART_BUSY) {
            metrics.busy();
        } else if (status == HttpStatus.CONFLICT) {
            metrics.conflict(refusal);
        }
        ResponseEntity.BodyBuilder answer = ResponseEntity.status(status);
        // A second later nobody has switched the checkout on.
        if (status == HttpStatus.SERVICE_UNAVAILABLE && refusal != Refusal.CHECKOUT_NOT_OPEN) {
            answer.header(HttpHeaders.RETRY_AFTER, "1");
        }
        return answer.body(error(status, refusal.name(), messageOf(refusal), null, request.getRequestURI()));
    }

    private static HttpStatus statusOf(Refusal refusal) {
        return switch (refusal) {
            case ITEM_NOT_FOUND, LINE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case SIGNED_IN_USER_CHANGED, CART_FULL, CART_STORES_FULL, IDEMPOTENCY_KEY_REUSED, CART_CHANGED,
                 CHECKOUT_IN_PROGRESS, CHECKOUT_CONTENT_CHANGED, CHECKOUT_BLOCKED, PRICES_CHANGED -> HttpStatus.CONFLICT;
            case STORE_UNAVAILABLE, CART_BUSY, CHECKOUT_NOT_OPEN, PRICE_UNKNOWN -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }

    private static String messageOf(Refusal refusal) {
        return switch (refusal) {
            case SIGNED_IN_USER_CHANGED -> "Another user is signed in, reload the page";
            case ITEM_NOT_FOUND -> "The store does not sell this item";
            case LINE_NOT_FOUND -> "The item is not in the cart";
            case CART_FULL -> "The cart holds 100 different items already";
            case CART_STORES_FULL -> "The cart holds items of 10 stores already";
            case IDEMPOTENCY_KEY_REUSED -> "The Idempotency-Key was used for another add";
            case CART_CHANGED -> "The cart has changed, reload the page";
            case CHECKOUT_IN_PROGRESS -> "An order is being placed from this cart, it cannot change now";
            case CHECKOUT_NOT_OPEN -> "Orders cannot be placed now";
            case CHECKOUT_CONTENT_CHANGED -> "This cart is being ordered already, with other delivery data";
            case CHECKOUT_BLOCKED -> "A store or an item of the cart cannot be ordered now, reload the page";
            case PRICE_UNKNOWN -> "The current prices are not known now, try again";
            case PRICES_CHANGED -> "The prices have changed, reload the page";
            case STORE_UNAVAILABLE -> "The item cannot be checked now, try again";
            case CART_BUSY -> "The service is busy, try again";
        };
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(@NonNull HttpMessageNotReadableException ex,
                                                                  @NonNull HttpHeaders headers,
                                                                  @NonNull HttpStatusCode status,
                                                                  @NonNull WebRequest request) {
        log.info("Refused: {}", VALIDATION_FAILED);
        return ResponseEntity.badRequest().body(error(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, "Validation failed",
                List.of("The body must be a JSON object with the fields of this call"), path(request)));
    }

    /** Spring's own errors; their headers (e.g. Allow) are kept. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(@NonNull Exception ex, @Nullable Object body,
                                                             @NonNull HttpHeaders headers,
                                                             @NonNull HttpStatusCode statusCode,
                                                             @NonNull WebRequest request) {
        HttpStatus resolved = HttpStatus.resolve(statusCode.value());
        HttpStatus status = resolved == null ? HttpStatus.INTERNAL_SERVER_ERROR : resolved;
        if (status.is5xxServerError()) {
            logError(ex);
        } else {
            log.info("Refused: {}", status.name());
        }
        return new ResponseEntity<>(error(status, status.name(), status.getReasonPhrase(), null, path(request)), headers,
                status);
    }

    /** 401 and 403 from oms-core's exceptions: the class only. */
    @Override
    protected void logDenied(Exception ex) {
        log.warn("Denied: {}", ex.getClass().getSimpleName());
    }

    @Override
    protected void logError(Exception ex) {
        log.error("Unexpected failure", Redacted.of(ex));
    }

    private static String path(WebRequest request) {
        return request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : null;
    }

    private static ErrorResponse error(HttpStatus status, String code, String message, List<String> errors, String path) {
        return ErrorResponse.builder().timestamp(Instant.now()).status(status.value()).error(message).errors(errors)
                .code(code).path(path).build();
    }
}
