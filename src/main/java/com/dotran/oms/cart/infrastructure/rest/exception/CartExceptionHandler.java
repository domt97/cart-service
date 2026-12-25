package com.dotran.oms.cart.infrastructure.rest.exception;

import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.cart.infrastructure.persistence.DatabaseFailures;
import jakarta.servlet.http.HttpServletRequest;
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
 * {@code ValidationException} and {@code BusinessException} still answer and log their message: handle each new one here.
 * Framework errors (404 for an unknown path, 405, 406 ...) have the status name as code.
 */
@Slf4j
@RestControllerAdvice
public class CartExceptionHandler extends GlobalExceptionHandler {

    static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    static final String CART_BUSY = "CART_BUSY";

    /** Busy or not reachable: 503. A write may have been saved; repeating the call is safe. Anything else is a fault: 500. */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ErrorResponse> database(RuntimeException ex, HttpServletRequest request) {
        if (!DatabaseFailures.isBusy(ex)) {
            return ResponseEntity.internalServerError().body(handleUnexpected(ex, request));
        }
        log.warn("Database busy", Redacted.of(ex));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "1")
                .body(error(HttpStatus.SERVICE_UNAVAILABLE, CART_BUSY, "The service is busy, try again", null,
                        request.getRequestURI()));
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
