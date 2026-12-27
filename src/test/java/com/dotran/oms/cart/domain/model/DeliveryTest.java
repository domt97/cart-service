package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.InvalidFieldException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** The cases of order-service's PlaceCheckoutValidatorTest: what it refuses must never be sent. */
@DisplayName("The delivery data of a checkout (BR-ORD-15)")
class DeliveryTest {

    private static final String EMOJI = "\uD83D\uDE00";
    private static final List<String> FIELDS = List.of("address.line1", "address.line2", "address.ward", "address.district", "address.city",
            "address.country", "address.postalCode", "recipientName", "phone");

    private static Delivery with(String field, String value) {
        String[] f = {"1 Le Loi", null, "Ben Nghe", "1", "Ho Chi Minh", "VN", null, "Nguyen Van A", "0901234567"};
        f[FIELDS.indexOf(field)] = value;
        return new Delivery(new Delivery.Address(f[0], f[1], f[2], f[3], f[4], f[5], f[6]), f[7], f[8]);
    }

    private static void refused(String field, String value) {
        InvalidFieldException e = catchThrowableOfType(() -> with(field, value), InvalidFieldException.class);
        assertThat(e).as("%s = %.20s", field, value).isNotNull();
        assertThat(e.getRules()).singleElement().asString().startsWith("delivery." + field + " must be");
    }

    @ParameterizedTest
    @CsvSource({"address.line1, 255", "address.line2, 255", "address.ward, 100", "address.district, 100", "address.city, 100",
            "address.postalCode, 20", "recipientName, 255", "phone, 32"})
    @DisplayName("a text at its limit passes, one more does not; an emoji counts as one; no NUL and no lone surrogate")
    void limits(String field, int max) {
        assertThat(with(field, "a".repeat(max))).isNotNull();
        assertThat(with(field, EMOJI.repeat(max))).isNotNull();
        for (String bad : new String[]{"a".repeat(max + 1), EMOJI.repeat(max + 1), "a\u0000b", "a\uD800", "\uDC00", "\uDC00\uD800"}) {
            refused(field, bad);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"address.line1", "address.city", "recipientName", "phone"})
    @DisplayName("a required text: not absent and not blank, as Java means it; a no-break space is not blank")
    void required(String field) {
        for (String blank : new String[]{null, "", " ", "\u3000", "\u001F"}) {
            refused(field, blank);
        }
        assertThat(with(field, "\u00A0")).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"address.line2", "address.ward", "address.district", "address.postalCode"})
    @DisplayName("an optional text that is blank counts as absent, whatever its length")
    void optional(String field) {
        for (String blank : new String[]{"", " ", " ".repeat(300), "\u3000"}) {
            assertThat(with(field, blank)).isEqualTo(with(field, null));
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "vn", "V", "VNM", "VN\n", "V1", "\u00C0\u00C0"})
    @DisplayName("a country is two capital letters")
    void country(String country) {
        refused("address.country", country);
    }

    @Test
    @DisplayName("every wrong field is named at once, never its value; texts are kept as typed and never printed")
    void all() {
        String wrong = "ZQ".repeat(200);
        InvalidFieldException e = catchThrowableOfType(
                () -> new Delivery.Address(wrong, wrong, wrong, wrong, wrong, wrong, wrong), InvalidFieldException.class);
        assertThat(e.getRules()).hasSize(7);
        assertThat(e.getMessage()).doesNotContain("ZQ");
        assertThat(catchThrowableOfType(() -> new Delivery(null, wrong, null), InvalidFieldException.class).getRules()).hasSize(3);

        Delivery typed = with("recipientName", " ZQ Lan ");
        assertThat(typed.recipientName()).isEqualTo(" ZQ Lan ");
        assertThat(typed.toString() + typed.address()).isEqualTo("Delivery[redacted]Address[redacted]");
    }
}
