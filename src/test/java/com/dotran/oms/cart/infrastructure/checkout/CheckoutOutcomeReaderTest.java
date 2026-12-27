package com.dotran.oms.cart.infrastructure.checkout;

import com.dotran.oms.cart.domain.model.CheckoutOutcome.Placed;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Rejected;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomeReader.Read;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Reading an outcome")
class CheckoutOutcomeReaderTest {

    private static final UUID ID = UUID.randomUUID();
    private static final String ORDER = "{\"orderId\":\"%1$s\",\"merchantId\":\"%1$s\",\"storeId\":\"%1$s\",\"orderNumber\":\"ZQ-1\"}"
            .formatted(ID);

    private static JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static Read rejected(String reasons) {
        return CheckoutOutcomeReader.rejected(ID, json(reasons));
    }

    private static List<RejectionReason> reasons(Read read) {
        return ((Rejected) read.outcome()).reasons();
    }

    @Test
    @DisplayName("1 to 10 orders, each complete; the text form shows no order number")
    void orders() {
        Placed placed = (Placed) CheckoutOutcomeReader.placed(ID, json("[" + ORDER + "]")).outcome();
        assertThat(placed.orders()).singleElement().satisfies(order -> assertThat(order.orderNumber()).isEqualTo("ZQ-1"));
        assertThat(placed.toString()).contains(ID.toString()).doesNotContain("ZQ-1");
        assertThat(((Placed) CheckoutOutcomeReader.placed(ID, json("[" + String.join(",", Collections.nCopies(10, ORDER)) + "]"))
                .outcome()).orders()).hasSize(10);
        assertThatThrownBy(() -> CheckoutOutcomeReader.placed(ID, json("[" + String.join(",", Collections.nCopies(11, ORDER)) + "]")))
                .hasMessage("orders");
        assertThatThrownBy(() -> CheckoutOutcomeReader.placed(ID, null)).hasMessage("orders");
        for (String none : new String[]{"[]", "null", "{}", "\"x\""}) {
            assertThatThrownBy(() -> CheckoutOutcomeReader.placed(ID, json(none))).hasMessage("orders");
        }
    }

    @ParameterizedTest
    @CsvSource({"orderId,1-2-3-4-5", "merchantId,ZQ", "storeId,", "orderNumber,", "orderNumber,ZQ\\u0000"})
    @DisplayName("an order that lacks something is refused, and only the field is named")
    void badOrder(String field, String value) {
        String bad = ORDER.replaceFirst("(\"" + field + "\":\")[^\"]*", "$1" + (value == null ? "" : value.replace("\\", "\\\\")));
        assertThatThrownBy(() -> CheckoutOutcomeReader.placed(ID, json("[" + bad + "]")))
                .isInstanceOf(InvalidCheckoutOutcomeException.class).hasMessage("orders." + field);
        assertThatThrownBy(() -> CheckoutOutcomeReader.placed(ID, json("[" + ORDER.replace(field, "other") + "]")))
                .hasMessage("orders." + field);
    }

    @Test
    @DisplayName("a reason with everything; the text form shows no SKU")
    void reason() {
        Read read = rejected("[{\"storeId\":\"" + ID + "\",\"sku\":\"ZQTEA\",\"code\":\"INSUFFICIENT_STOCK\"},"
                + "{\"storeId\":\"" + ID + "\",\"code\":\"DELIVERY_FEE_CHANGED\",\"deliveryFee\":{\"amount\":2.5E+4,\"currency\":\"VND\"}},"
                + "{\"code\":\"SOMETHING_NEW\"}]");
        assertThat(read.dropped()).isZero();
        assertThat(reasons(read)).extracting(RejectionReason::isKnown).containsExactly(true, true, false);
        assertThat(reasons(read).get(0).sku().value()).isEqualTo("ZQTEA");
        assertThat(reasons(read).get(1).deliveryFee().amount()).isEqualByComparingTo("25000");
        assertThat(reasons(read).get(2)).isEqualTo(new RejectionReason(null, null, "SOMETHING_NEW", null));
        assertThat(read.toString()).doesNotContain("ZQTEA");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "{}", "5", "\"x\""})
    @DisplayName("a refusal without readable reasons is still a refusal")
    void noReasons(String reasons) {
        assertThat(reasons(rejected(reasons))).isEmpty();
        assertThat(rejected(reasons).dropped()).isEqualTo(1);
        assertThat(reasons(CheckoutOutcomeReader.rejected(ID, null))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"storeId\":\"1-2-3-4-5\"", "\"storeId\":5", "\"sku\":5", "\"sku\":\" \"", "\"sku\":\"a\\u0000\"",
            "\"deliveryFee\":5", "\"deliveryFee\":{}", "\"deliveryFee\":{\"amount\":-1,\"currency\":\"VND\"}",
            "\"deliveryFee\":{\"amount\":\"1\",\"currency\":\"VND\"}", "\"deliveryFee\":{\"amount\":1e999,\"currency\":\"VND\"}",
            "\"deliveryFee\":{\"amount\":1.005,\"currency\":\"VND\"}", "\"deliveryFee\":{\"amount\":1,\"currency\":\"vnd\"}"})
    @DisplayName("a detail that cannot be read is left out, the reason stays")
    void badDetail(String detail) {
        Read read = rejected("[{\"code\":\"STORE_CLOSED\"," + detail + "}]");
        assertThat(reasons(read)).containsExactly(new RejectionReason(null, null, "STORE_CLOSED", null));
        assertThat(read.dropped()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "5", "null", "{\"code\":null}", "{\"code\":7}", "{\"code\":\"\"}", "{\"code\":\"A\\u0000\"}"})
    @DisplayName("a reason without a code is left out, the others stay")
    void noCode(String reason) {
        Read read = rejected("[" + reason + ",{\"code\":\"STALE\"}]");
        assertThat(reasons(read)).extracting(RejectionReason::code).containsExactly("STALE");
        assertThat(read.dropped()).isEqualTo(1);
    }

    @Test
    @DisplayName("a version is a whole number from 0")
    void version() {
        assertThat(CheckoutOutcomeReader.version(json("0"), "v")).isZero();
        assertThat(CheckoutOutcomeReader.version(json("9007199254740993"), "v")).isEqualTo(9007199254740993L);
        for (String wrong : new String[]{"-1", "3.7", "1e30", "1e999", "\"3\"", "null", "true"}) {
            assertThatThrownBy(() -> CheckoutOutcomeReader.version(json(wrong), "v")).as(wrong)
                    .isInstanceOf(InvalidCheckoutOutcomeException.class).hasMessage("v");
        }
    }
}
