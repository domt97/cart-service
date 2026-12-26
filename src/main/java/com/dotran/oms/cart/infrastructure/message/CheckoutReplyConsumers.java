package com.dotran.oms.cart.infrastructure.message;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomeReader;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomeReader.Read;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomes;
import com.dotran.oms.cart.infrastructure.checkout.InvalidCheckoutOutcomeException;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics.Via;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.stream.StreamSupport;

/**
 * order-service's final outcomes of the checkouts (ADR 0007), key cartId. Each only reads the record and applies it, which is safe to
 * repeat; every failure goes to the error handler (KafkaErrorHandlingConfig). Poll sizing: app.checkout.replies in application.yaml.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CheckoutReplyConsumers {

    private static final String CONTENT_MISMATCH = "CONTENT_MISMATCH";

    private final OutboxPayloadDecoder decoder;
    private final CheckoutOutcomes outcomes;
    private final MdcPropagation mdcPropagation;

    // Topics are literals: oms-workspace scripts/extract_facts.py reads them from the source.

    @KafkaListener(topics = "CheckoutPlaced", groupId = "cart-checkout-placed",
            autoStartup = "${app.checkout.replies.enabled}", properties = "max.poll.records=5")
    public void placed(ConsumerRecord<String, String> record) throws JsonProcessingException {
        handle(record, "CheckoutPlaced");
    }

    @KafkaListener(topics = "CheckoutRejected", groupId = "cart-checkout-rejected",
            autoStartup = "${app.checkout.replies.enabled}", properties = "max.poll.records=5")
    public void rejected(ConsumerRecord<String, String> record) throws JsonProcessingException {
        handle(record, "CheckoutRejected");
    }

    private void handle(ConsumerRecord<String, String> record, String type) throws JsonProcessingException {
        try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
            if (record.value() == null) {
                log.warn("{} record without a value (tombstone); ignored", type);
                return;
            }
            CheckoutReplyMessage message = decoder.decode(record.value(), CheckoutReplyMessage.class);
            if (!type.equals(CheckoutOutcomeReader.text(message.eventType()))) {
                throw new InvalidCheckoutOutcomeException("eventType");
            }
            mdc.put(MdcKeys.EVENT_ID, CheckoutOutcomeReader.uuid(message.eventId(), "eventId"));
            CheckoutKey key = new CheckoutKey(CustomerId.of(CheckoutOutcomeReader.uuid(message.customerId(), "customerId")),
                    CartId.of(CheckoutOutcomeReader.uuid(message.cartId(), "cartId")),
                    CheckoutOutcomeReader.version(message.cartVersion(), "cartVersion"));
            if ("CheckoutPlaced".equals(type)) {
                outcomes.apply(key, CheckoutOutcomeReader.placed(checkoutId(message), message.orders()), Via.REPLY);
            } else if (isMismatch(message)) {
                outcomes.contentMismatch(key, Via.REPLY);
            } else {
                Read refused = CheckoutOutcomeReader.rejected(checkoutId(message), message.reasons());
                outcomes.apply(key, refused, Via.REPLY);
            }
        }
    }

    private static UUID checkoutId(CheckoutReplyMessage message) {
        return CheckoutOutcomeReader.uuid(message.checkoutId(), "checkoutId");
    }

    /** order-service leaves the checkoutId out only then; the code is looked at too, in case that ever changes. */
    private static boolean isMismatch(CheckoutReplyMessage message) {
        JsonNode reasons = message.reasons();
        return message.checkoutId() == null || message.checkoutId().isNull() || reasons != null && StreamSupport
                .stream(reasons.spliterator(), false).anyMatch(reason -> CONTENT_MISMATCH.equals(CheckoutOutcomeReader.text(reason.get("code"))));
    }
}
