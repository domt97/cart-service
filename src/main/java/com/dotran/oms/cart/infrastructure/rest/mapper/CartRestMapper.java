package com.dotran.oms.cart.infrastructure.rest.mapper;

import com.dotran.oms.cart.application.command.AddLineCmd;
import com.dotran.oms.cart.application.command.ClearCartCmd;
import com.dotran.oms.cart.application.command.RemoveLineCmd;
import com.dotran.oms.cart.application.command.SetQuantityCmd;
import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.ChangedLine;
import com.dotran.oms.cart.domain.exception.InvalidFieldException;
import com.dotran.oms.cart.domain.model.CartLine;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.Note;
import com.dotran.oms.cart.domain.model.NoteChange;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.cart.infrastructure.rest.dto.AddLineRequest;
import com.dotran.oms.cart.infrastructure.rest.dto.CartSummaryResponse;
import com.dotran.oms.cart.infrastructure.rest.dto.ChangedLineResponse;
import com.dotran.oms.cart.infrastructure.rest.dto.ClearCartRequest;
import com.dotran.oms.cart.infrastructure.rest.dto.SetQuantityRequest;
import com.dotran.oms.cart.infrastructure.rest.exception.InvalidRequestException;
import com.dotran.oms.cart.infrastructure.security.CustomerIds;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.logging.LogSanitizer;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Requests to commands: every wrong value is reported in one answer, by its rule and never by its value. */
@UtilityClass
public class CartRestMapper {

    public static AddLineCmd toCommand(CustomerId customerId, String expectedUser, String idempotencyKey,
                                       AddLineRequest request) {
        List<String> errors = new ArrayList<>();
        CustomerId expected = check(errors, () -> expectedUser(expectedUser));
        UUID key = check(errors, () -> uuid("The header Idempotency-Key", idempotencyKey));
        UUID merchant = check(errors, () -> uuid("merchantId", request.merchantId()));
        UUID store = check(errors, () -> uuid("storeId", request.storeId()));
        UUID product = check(errors, () -> uuid("productId", request.productId()));
        SkuCode sku = check(errors, () -> new SkuCode(request.sku()));
        Quantity quantity = check(errors, () -> quantity(request.quantity()));
        refuseIfAny(errors);
        return new AddLineCmd(customerId, expected, key,
                new Item(MerchantId.of(merchant), StoreId.of(store), ProductId.of(product), sku), quantity);
    }

    public static SetQuantityCmd toCommand(CustomerId customerId, String expectedUser, String lineId,
                                           SetQuantityRequest request) {
        List<String> errors = new ArrayList<>();
        CustomerId expected = check(errors, () -> expectedUser(expectedUser));
        UUID line = check(errors, () -> uuid("lineId", lineId));
        Quantity quantity = check(errors, () -> quantity(request.quantity()));
        NoteChange note = check(errors, () -> note(request.note()));
        refuseIfAny(errors);
        return new SetQuantityCmd(customerId, expected, line, quantity, note);
    }

    public static RemoveLineCmd toCommand(CustomerId customerId, String expectedUser, String lineId) {
        List<String> errors = new ArrayList<>();
        CustomerId expected = check(errors, () -> expectedUser(expectedUser));
        UUID line = check(errors, () -> uuid("lineId", lineId));
        refuseIfAny(errors);
        return new RemoveLineCmd(customerId, expected, line);
    }

    public static ClearCartCmd toCommand(CustomerId customerId, String expectedUser, ClearCartRequest request) {
        List<String> errors = new ArrayList<>();
        CustomerId expected = check(errors, () -> expectedUser(expectedUser));
        UUID cart = check(errors, () -> uuid("cartId", request.cartId()));
        Long version = check(errors, () -> version(request.version()));
        refuseIfAny(errors);
        return new ClearCartCmd(customerId, expected, CartId.of(cart), version);
    }

    public static CartSummaryResponse toResponse(CartSummary cart) {
        return new CartSummaryResponse(cart.customerId().getValue(), cartId(cart), cart.version(), cart.itemCount(),
                cart.lineCount());
    }

    public static ChangedLineResponse toResponse(ChangedLine changed) {
        CartSummary cart = changed.cart();
        return new ChangedLineResponse(cart.customerId().getValue(), cartId(cart), cart.version(), cart.itemCount(),
                cart.lineCount(), line(changed.line()));
    }

    private static UUID cartId(CartSummary cart) {
        return cart.cartId() == null ? null : cart.cartId().getValue();
    }

    private static ChangedLineResponse.Line line(CartLine line) {
        return line == null ? null
                : new ChangedLineResponse.Line(line.id(), line.quantity().value(), line.quantity().isMaximum());
    }

    private static CustomerId expectedUser(String header) {
        return CustomerIds.parse(header).orElseThrow(
                () -> new InvalidFieldException("The header X-Expected-User must be the id of the user the page shows"));
    }

    private static UUID uuid(String field, String text) {
        if (!LogSanitizer.isUuid(text)) {
            throw new InvalidFieldException(field + " must be a UUID");
        }
        return UUID.fromString(text);
    }

    /** Only a whole JSON number, and its range before it is narrowed: 4294967297 is not 1. */
    private static Quantity quantity(JsonNode node) {
        return new Quantity(node != null && node.isIntegralNumber() && node.canConvertToInt() ? node.intValue() : 0);
    }

    /** Absent keeps the note, null or blank removes it, whatever its length. */
    private static NoteChange note(JsonNode node) {
        if (node == null) {
            return NoteChange.KEEP;
        }
        if (node.isNull() || node.isTextual() && node.textValue().isBlank()) {
            return NoteChange.to(null);
        }
        return NoteChange.to(new Note(node.textValue())); // null for anything that is not a text
    }

    private static Long version(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 0) {
            throw new InvalidFieldException("version must be the version of the cart the page shows");
        }
        return node.longValue();
    }

    private static <T> T check(List<String> errors, Supplier<T> value) {
        try {
            return value.get();
        } catch (InvalidFieldException e) {
            errors.add(e.getMessage());
            return null;
        }
    }

    private static void refuseIfAny(List<String> errors) {
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
    }
}
