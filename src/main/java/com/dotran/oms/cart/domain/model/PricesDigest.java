package com.dotran.oms.cart.domain.model;

import lombok.experimental.UtilityClass;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;

/**
 * One value for what a page showed: the cart, its version, and the quantity, current price and currency of each line. The checkout sends
 * it back; another value means that the shopper has to look again (BR-CRT-08). Clients never read anything into it.
 */
@UtilityClass
public class PricesDigest {

    /** Change it with the formula: every page then only asks its shopper to confirm once more. */
    private static final String FORMULA = "cart-prices-1";

    /** Null for a cart without lines, or with a line whose current price is not known or not usable. */
    public static String of(Cart cart, CartPage page) {
        List<CartPage.Line> lines = page.stores().stream().flatMap(store -> store.lines().stream()).toList();
        if (lines.isEmpty() || !lines.stream().allMatch(CartPage.Line::current)) {
            return null;
        }
        StringBuilder shown = new StringBuilder(FORMULA).append('\n').append(cart.getId().getValue()).append('\n')
                .append(cart.getVersion());
        lines.stream().sorted(Comparator.comparing(line -> line.saved().id())).forEach(line ->
                shown.append('\n').append(line.saved().id()).append(' ').append(line.saved().quantity().value()).append(' ')
                        .append(line.shown().price().toPlainString()).append(' ').append(line.shown().currency()));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(shown.toString()));
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }
}
