package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.InvalidFieldException;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Where an order goes and who takes it, as typed at the checkout (BR-ORD-15). The limits are exactly those of order-service, whose
 * refusal would be stored for good. Texts are kept as typed; an optional one that is blank counts as absent, whatever its length.
 * Personal data: never logged.
 *
 * @throws InvalidFieldException with one rule for each wrong field
 */
public record Delivery(Address address, String recipientName, String phone) {

    private static final int MAX_LINE = 255;
    private static final int MAX_AREA = 100;
    private static final int MAX_POSTAL_CODE = 20;
    private static final int MAX_PHONE = 32;
    private static final Pattern COUNTRY = Pattern.compile("[A-Z]{2}");

    public Delivery {
        List<String> broken = new ArrayList<>();
        if (address == null) {
            broken.add("delivery.address must be there");
        }
        required(broken, "delivery.recipientName", recipientName, MAX_LINE);
        required(broken, "delivery.phone", phone, MAX_PHONE);
        refuseIfAny(broken);
    }

    /** {@code line2}, {@code ward}, {@code district} and {@code postalCode} are null when there is none. */
    public record Address(String line1, String line2, String ward, String district, String city, String country, String postalCode) {

        public Address {
            List<String> broken = new ArrayList<>();
            required(broken, "delivery.address.line1", line1, MAX_LINE);
            line2 = optional(broken, "delivery.address.line2", line2, MAX_LINE);
            ward = optional(broken, "delivery.address.ward", ward, MAX_AREA);
            district = optional(broken, "delivery.address.district", district, MAX_AREA);
            required(broken, "delivery.address.city", city, MAX_AREA);
            if (country == null || !COUNTRY.matcher(country).matches()) {
                broken.add("delivery.address.country must be a country code of two capital letters");
            }
            postalCode = optional(broken, "delivery.address.postalCode", postalCode, MAX_POSTAL_CODE);
            refuseIfAny(broken);
        }

        @Override
        public String toString() {
            return "Address[redacted]";
        }
    }

    private static void required(List<String> broken, String field, String text, int max) {
        if (text == null || text.isBlank() || !Texts.storable(text, max)) {
            broken.add(field + " must be a text of 1 to " + max + " characters");
        }
    }

    private static String optional(List<String> broken, String field, String text, int max) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (!Texts.storable(text, max)) {
            broken.add(field + " must be a text of at most " + max + " characters");
        }
        return text;
    }

    private static void refuseIfAny(List<String> broken) {
        if (!broken.isEmpty()) {
            throw new InvalidFieldException(broken);
        }
    }

    @Override
    public String toString() {
        return "Delivery[redacted]";
    }
}
