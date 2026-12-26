package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.InvalidFieldException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static com.dotran.oms.cart.support.TestItems.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Quantity, SkuCode, ItemSnapshot")
class ItemValuesTest {

    @ParameterizedTest
    @ValueSource(ints = {Integer.MIN_VALUE, -1, 0, 100, Integer.MAX_VALUE})
    void wrongQuantity(int value) {
        assertThatThrownBy(() -> new Quantity(value)).isInstanceOf(InvalidFieldException.class);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "A\u0000B", "\uD83C", "\uDF75x"})
    @DisplayName("no SKU: nothing, blank, NUL, half a character; the message never holds it")
    void wrongSku(String value) {
        assertThatThrownBy(() -> new SkuCode(value)).isInstanceOf(InvalidFieldException.class)
                .hasMessage("sku must be a text of 1 to 100 characters");
    }

    @Test
    @DisplayName("a SKU counts characters, not Java chars, and is kept exactly")
    void sku() {
        assertThat(new SkuCode("\uD83C\uDF75".repeat(100)).value()).hasSize(200);
        assertThatThrownBy(() -> new SkuCode("a".repeat(101))).isInstanceOf(InvalidFieldException.class);
        assertThat(new SkuCode(" a,\"b ").value()).isEqualTo(" a,\"b ");
        assertThat(new SkuCode("TEA")).hasToString("SkuCode[redacted]");
    }

    @Test
    @DisplayName("a note: 1 to 100 characters, kept as typed, never printed")
    void note() {
        assertThat(new Note("\uD83C\uDF75".repeat(100)).value()).hasSize(200);
        assertThat(new Note(" two\nlines ").value()).isEqualTo(" two\nlines ");
        assertThat(new Note("my number")).hasToString("Note[redacted]");
        for (String wrong : new String[]{null, "", " \n", "a".repeat(101), "A\u0000B", "\uD83C"}) {
            assertThatThrownBy(() -> new Note(wrong)).isInstanceOf(InvalidFieldException.class)
                    .hasMessage("note must be a text of at most 100 characters");
        }
    }

    @Test
    @DisplayName("120000 and 120000.00 are the same price; an incomplete item is none")
    void snapshot() {
        assertThat(priced("120000")).isEqualTo(priced("120000.00")).isNotEqualTo(priced("120000.01"));
        assertThat(priced("9999999999999999.99").price().precision()).isEqualTo(18);
        for (String price : new String[]{"-1", "1.005", "10000000000000000", "1E+999999999"}) {
            assertThatThrownBy(() -> priced(price)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new ItemSnapshot(null, "Tea", null, null, BigDecimal.ONE, "VND"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ItemSnapshot("Shop", "Tea", null, null, null, "VND"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ItemSnapshot("Shop", "Tea", null, null, BigDecimal.ONE, null))
                .isInstanceOf(IllegalArgumentException.class);
        new ItemSnapshot("a".repeat(255), "b".repeat(255), "c".repeat(255), null, BigDecimal.ONE, "VND");
        for (String wrong : new String[]{"a".repeat(256), "NUL\u0000", "\uD83C"}) {
            assertThatThrownBy(() -> new ItemSnapshot(wrong, "Tea", null, null, BigDecimal.ONE, "VND"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new ItemSnapshot("Shop", "Tea", wrong, null, BigDecimal.ONE, "VND"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
