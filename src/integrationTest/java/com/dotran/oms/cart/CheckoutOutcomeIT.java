package com.dotran.oms.cart;

import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase.Result;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.cart.domain.model.RejectionReason.DeliveryFee;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("The outcome of a checkout")
class CheckoutOutcomeIT extends PostgresIT {

    @Autowired
    private ApplyCheckoutOutcomeUseCase useCase;

    private final UUID checkoutId = UUID.randomUUID();
    private final UUID storeId = UUID.randomUUID();
    private CartClient lan;
    private TestItem tea;
    private CheckoutKey key;

    @BeforeEach
    void ordering() {
        lan = customer();
        tea = OTHERS.sell(TestItem.of("TEA"), "1000");
        lan.add(tea, 2);
        key = startCheckout(lan);
    }

    private CheckoutOutcome.Placed placed() {
        return new CheckoutOutcome.Placed(checkoutId, List.of(new PlacedOrder(OrderId.of(checkoutId), MerchantId.of(storeId),
                StoreId.of(storeId), "HN_Q1-261226-7")));
    }

    private CheckoutOutcome.Rejected rejected() {
        return new CheckoutOutcome.Rejected(checkoutId, List.of(
                new RejectionReason(StoreId.of(storeId), new SkuCode("Trà \"sữa\""), "INSUFFICIENT_STOCK", null),
                new RejectionReason(StoreId.of(storeId), null, "DELIVERY_FEE_CHANGED", new DeliveryFee(new BigDecimal("30000"), "VND")),
                new RejectionReason(null, null, "SOMETHING_NEW", null)));
    }

    private Map<String, Object> row(String sql) {
        return jdbc.queryForMap(sql);
    }

    private String state() {
        return jdbc.queryForObject("SELECT c.status || c.version || ' ' || k.status FROM carts c JOIN cart_checkouts k ON k.cart_id = c.id "
                + "AND k.customer_id = c.customer_id WHERE c.id = ?", String.class, key.cartId().getValue());
    }

    @Test
    @DisplayName("placed: the cart is closed in its version, the orders are kept and what was sent is gone; a copy changes nothing")
    void ordered() {
        assertThat(useCase.apply(key, placed())).isEqualTo(Result.PLACED);
        assertThat(state()).isEqualTo("CHECKED_OUT1 PLACED");
        assertThat(row("SELECT closed_at IS NOT NULL AS closed FROM carts")).containsEntry("closed", true);
        assertThat(row("SELECT checkout_id, content, next_action_at, reasons, decided_at IS NOT NULL AS decided, orders->0->>'orderNumber' AS no, "
                + "orders->0->>'orderId' AS o, orders->0->>'merchantId' AS m, orders->0->>'storeId' AS s, attempts FROM cart_checkouts"))
                .containsEntry("checkout_id", checkoutId).containsEntry("content", null).containsEntry("next_action_at", null)
                .containsEntry("reasons", null).containsEntry("decided", true).containsEntry("no", "HN_Q1-261226-7")
                .containsEntry("o", checkoutId.toString()).containsEntry("m", storeId.toString()).containsEntry("s", storeId.toString())
                .containsEntry("attempts", 1);
        Object before = row("SELECT c.*, k.decided_at FROM carts c, cart_checkouts k");
        assertThat(useCase.apply(key, placed())).isEqualTo(Result.DUPLICATE);
        assertThat(useCase.apply(key, rejected())).isEqualTo(Result.CONTRADICTION);
        assertThat(row("SELECT c.*, k.decided_at FROM carts c, cart_checkouts k")).isEqualTo(before);
        assertThat(lan.page().counts()).as("no cart any more").isEqualTo("null/0/0");
        assertThat(lan.add(tea, 1).counts()).isEqualTo("1/1/1");
    }

    @Test
    @DisplayName("refused: the cart is open in a new version with its lines and 7 new days, and usable at once; the reasons are kept")
    void refused() {
        jdbc.update("UPDATE carts SET last_activity_at = now() - interval '2000 hours'");
        assertThat(lan.add(tea, 1).code()).isEqualTo("CHECKOUT_IN_PROGRESS");
        assertThat(useCase.apply(key, rejected())).isEqualTo(Result.REJECTED);
        assertThat(state()).isEqualTo("ACTIVE2 REJECTED");
        assertThat(row("SELECT closed_at, last_activity_at > now() - interval '1 minute' AS used FROM carts"))
                .containsEntry("closed_at", null).containsEntry("used", true);
        assertThat(row("SELECT content, orders, reasons->0->>'sku' AS sku, reasons->0->>'storeId' AS s, reasons->0 ? 'deliveryFee' AS fee, "
                + "(reasons->1->'deliveryFee'->>'amount')::numeric = 30000 AS amount, reasons->1->'deliveryFee'->>'currency' AS cur, "
                + "reasons->2 = '{\"code\":\"SOMETHING_NEW\"}' AS bare FROM cart_checkouts"))
                .containsEntry("content", null).containsEntry("orders", null).containsEntry("sku", "Trà \"sữa\"")
                .containsEntry("s", storeId.toString()).containsEntry("fee", false).containsEntry("amount", true)
                .containsEntry("cur", "VND").containsEntry("bare", true);
        assertThat(lan.page().counts()).isEqualTo("2/2/1");
        assertThat(lan.add(tea, 1).counts()).isEqualTo("3/3/1");
        assertThat(useCase.apply(key, rejected())).as("a late copy, the cart went on").isEqualTo(Result.DUPLICATE);
        assertThat(lan.page().counts()).isEqualTo("3/3/1");
    }

    @Test
    @DisplayName("a refusal without any reason opens the cart too")
    void noReasons() {
        assertThat(useCase.apply(key, new CheckoutOutcome.Rejected(checkoutId, List.of()))).isEqualTo(Result.REJECTED);
        assertThat(state()).isEqualTo("ACTIVE2 REJECTED");
    }

    @Test
    @DisplayName("another customer, version or cart is unknown, and the running checkout stays as it is")
    void notThisOne() {
        assertThat(useCase.apply(new CheckoutKey(CustomerId.of(UUID.randomUUID()), key.cartId(), key.cartVersion()), rejected()))
                .isEqualTo(Result.UNKNOWN);
        assertThat(useCase.apply(new CheckoutKey(key.customerId(), key.cartId(), key.cartVersion() + 1), placed())).isEqualTo(Result.UNKNOWN);
        assertThat(state()).isEqualTo("CHECKING_OUT1 PLACING");
    }

    @Test
    @DisplayName("a late answer about an earlier version does not touch the checkout that runs now")
    void lateForEarlierVersion() {
        useCase.apply(key, rejected());
        CheckoutKey next = startCheckout(lan);
        assertThat(next.cartVersion()).isEqualTo(2);
        assertThat(useCase.apply(key, rejected())).isEqualTo(Result.DUPLICATE);
        assertThat(useCase.apply(key, placed())).isEqualTo(Result.CONTRADICTION);
        assertThat(jdbc.queryForObject("SELECT string_agg(status, ',' ORDER BY cart_version) FROM cart_checkouts", String.class))
                .isEqualTo("REJECTED,PLACING");
        assertThat(useCase.apply(next, placed())).isEqualTo(Result.PLACED);
    }

    @Test
    @DisplayName("a cart without its open checkout, or the other way round, fails and nothing is changed")
    void disagree() {
        jdbc.update("UPDATE carts SET status = 'ACTIVE'");
        assertThatThrownBy(() -> useCase.apply(key, rejected())).isInstanceOf(IllegalStateException.class);
        assertThat(state()).isEqualTo("ACTIVE1 PLACING");
        jdbc.update("UPDATE carts SET status = 'CHECKING_OUT'");
        jdbc.update("DELETE FROM cart_checkouts");
        assertThatThrownBy(() -> useCase.apply(key, rejected())).isInstanceOf(IllegalStateException.class);
        assertThat(row("SELECT status, version FROM carts")).containsEntry("status", "CHECKING_OUT").containsEntry("version", 1L);
    }

    @Test
    @DisplayName("two answers at once: the second waits for the first and is a copy")
    void atOnce() throws Exception {
        CompletableFuture<Result> second;
        try (Connection first = otherTransaction()) {
            update(first, "UPDATE carts SET status = 'ACTIVE', version = version + 1");
            update(first, "UPDATE cart_checkouts SET status = 'REJECTED', content = NULL, next_action_at = NULL, checkout_id = ?, "
                    + "reasons = '[]', decided_at = now()", checkoutId);
            second = CompletableFuture.supplyAsync(() -> useCase.apply(key, rejected()));
            awaitWaiting(1);
            first.commit();
        }
        assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(Result.DUPLICATE);
        assertThat(state()).isEqualTo("ACTIVE2 REJECTED");
    }

    @Test
    @DisplayName("somebody else holds the open checkout for a moment (a send of it): the outcome waits, then is applied")
    void whileItIsSentAgain() throws Exception {
        CompletableFuture<Result> outcome;
        try (Connection sender = otherTransaction()) {
            update(sender, "UPDATE cart_checkouts SET attempts = attempts + 1, next_action_at = now() + interval '1 minute'");
            outcome = CompletableFuture.supplyAsync(() -> useCase.apply(key, placed()));
            awaitWaiting(1);
            sender.commit();
        }
        assertThat(outcome.get(5, TimeUnit.SECONDS)).isEqualTo(Result.PLACED);
        assertThat(row("SELECT attempts, next_action_at FROM cart_checkouts")).containsEntry("attempts", 2).containsEntry("next_action_at", null);
    }

    @Test
    @DisplayName("a change of the cart at the same time waits for the outcome and then sees the open cart")
    void changeMeanwhile() throws Exception {
        String line = jdbc.queryForObject("SELECT id::text FROM cart_lines", String.class);
        CompletableFuture<CartClient.Answer> change;
        try (Connection outcome = otherTransaction()) {
            update(outcome, "UPDATE carts SET status = 'ACTIVE', version = version + 1");
            change = CompletableFuture.supplyAsync(() -> lan.set(line, 7));
            awaitWaiting(1);
            outcome.commit();
        }
        assertThat(change.get(5, TimeUnit.SECONDS).counts()).isEqualTo("3/7/1");
    }
}
