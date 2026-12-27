package com.dotran.oms.cart.infrastructure.message;

import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase.Result;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomes;
import com.dotran.oms.cart.infrastructure.checkout.InvalidCheckoutOutcomeException;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Replies of order-service")
class CheckoutReplyConsumersTest {

    private static final ObjectMapper JSON = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private final ApplyCheckoutOutcomeUseCase useCase = mock(ApplyCheckoutOutcomeUseCase.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CheckoutReplyConsumers consumers = new CheckoutReplyConsumers(new OutboxPayloadDecoder(JSON),
            new CheckoutOutcomes(useCase, new CartMetrics(registry)), new MdcPropagation(new MdcProperties()));

    private final UUID customerId = UUID.randomUUID();
    private final UUID cartId = UUID.randomUUID();
    private final UUID checkoutId = UUID.randomUUID();
    private final CheckoutKey key = new CheckoutKey(CustomerId.of(customerId), CartId.of(cartId), 4);

    @BeforeEach
    void applied() {
        when(useCase.apply(any(), any())).thenReturn(Result.REJECTED);
    }

    private ObjectNode reply(String type) {
        ObjectNode reply = JSON.createObjectNode().put("eventId", UUID.randomUUID().toString()).put("eventType", type)
                .put("occurredAt", "2026-12-26T03:00:00.123456Z").put("causationId", UUID.randomUUID().toString())
                .put("customerId", customerId.toString()).put("cartId", cartId.toString()).put("cartVersion", 4)
                .put("checkoutId", checkoutId.toString());
        if (type.equals("CheckoutPlaced")) {
            reply.putArray("orders").addObject().put("orderId", UUID.randomUUID().toString())
                    .put("merchantId", UUID.randomUUID().toString()).put("storeId", UUID.randomUUID().toString())
                    .put("orderNumber", "HN_Q1-261226-7");
        } else {
            reply.putArray("reasons").addObject().put("code", "STORE_CLOSED").put("storeId", UUID.randomUUID().toString());
        }
        return reply;
    }

    /** As Debezium publishes it: the payload as a JSON string. */
    private ConsumerRecord<String, String> record(String topic, JsonNode reply) throws Exception {
        return new ConsumerRecord<>(topic, 2, 17, cartId.toString(), JSON.writeValueAsString(reply.toString()));
    }

    private double count(String result) {
        return registry.counter("cart.checkout.outcomes", "result", result, "via", "REPLY").count();
    }

    private static void valid(String type, JsonNode reply) {
        assertThat(JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(CheckoutReplyConsumersTest.class
                .getResourceAsStream("/contracts/events/" + type + ".schema.json")).validate(reply)).isEmpty();
    }

    @Test
    @DisplayName("a reply as the contract has it is applied under its key, with the ids in the MDC, which is empty again afterwards")
    void applies() throws Exception {
        when(useCase.apply(any(), any())).thenAnswer(call -> {
            assertThat(MDC.get("kafkaTopic")).isEqualTo("CheckoutPlaced");
            assertThat(MDC.get("requestId")).isEqualTo("CheckoutPlaced-2-17");
            assertThat(MDC.get("eventId")).isNotNull();
            return Result.PLACED;
        });
        ObjectNode placed = reply("CheckoutPlaced");
        valid("CheckoutPlaced", placed);
        consumers.placed(record("CheckoutPlaced", placed));
        ArgumentCaptor<CheckoutOutcome> outcome = ArgumentCaptor.forClass(CheckoutOutcome.class);
        verify(useCase).apply(eq(key), outcome.capture());
        assertThat(outcome.getValue()).isInstanceOfSatisfying(CheckoutOutcome.Placed.class, it -> {
            assertThat(it.checkoutId()).isEqualTo(checkoutId);
            assertThat(it.orders()).singleElement().satisfies(order -> assertThat(order.orderNumber()).isEqualTo("HN_Q1-261226-7"));
        });
        assertThat(count("PLACED")).isEqualTo(1);
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    @DisplayName("a refusal with an unknown code and a bad detail is applied; both are counted once it is")
    void refusal() throws Exception {
        ObjectNode rejected = reply("CheckoutRejected");
        valid("CheckoutRejected", rejected);
        ((ObjectNode) rejected.get("reasons").get(0)).put("code", "BRAND_NEW").put("storeId", "nonsense");
        consumers.rejected(record("CheckoutRejected", rejected));
        verify(useCase).apply(eq(key), any(CheckoutOutcome.Rejected.class));
        when(useCase.apply(any(), any())).thenReturn(Result.DUPLICATE);
        consumers.rejected(record("CheckoutRejected", rejected));
        assertThat(count("REJECTED")).isEqualTo(1);
        assertThat(count("DUPLICATE")).isEqualTo(1);
        assertThat(registry.counter("cart.checkout.unknown.reasons", "what", "CODE").count()).isEqualTo(1);
        assertThat(registry.counter("cart.checkout.unknown.reasons", "what", "DETAIL").count()).isEqualTo(1);
    }

    @Test
    @DisplayName("CONTENT_MISMATCH, and a refusal without checkoutId, are no outcome: nothing is applied")
    void mismatch() throws Exception {
        ObjectNode asSent = reply("CheckoutRejected");
        asSent.remove("checkoutId");
        ((ObjectNode) asSent.get("reasons").get(0)).put("code", "CONTENT_MISMATCH");
        valid("CheckoutRejected", asSent);
        ObjectNode nullId = reply("CheckoutRejected").putNull("checkoutId");
        ObjectNode withId = reply("CheckoutRejected");
        withId.withArray("reasons").addObject().put("code", "CONTENT_MISMATCH");
        for (ObjectNode reply : List.of(asSent, nullId, withId)) {
            consumers.rejected(record("CheckoutRejected", reply));
        }
        verifyNoInteractions(useCase);
        assertThat(count("CONTENT_MISMATCH")).isEqualTo(3);
    }

    @Test
    @DisplayName("a tombstone is ignored")
    void tombstone() throws Exception {
        consumers.placed(new ConsumerRecord<>("CheckoutPlaced", 0, 1, cartId.toString(), null));
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {"eventId", "eventType", "customerId", "cartId", "cartVersion", "checkoutId"})
    @DisplayName("without a field of the key, or with a wrong one, it is refused; the message names only the field")
    void strict(String field) throws Exception {
        for (JsonNode wrong : new JsonNode[]{null, JSON.nullNode(), JSON.getNodeFactory().textNode("ZQ"), JSON.getNodeFactory().numberNode(3.7)}) {
            ObjectNode reply = reply("CheckoutPlaced");
            reply.set(field, wrong);
            if (wrong == null) {
                reply.remove(field);
            }
            ConsumerRecord<String, String> record = record("CheckoutPlaced", reply);
            assertThatThrownBy(() -> consumers.placed(record)).isInstanceOf(InvalidCheckoutOutcomeException.class).hasMessage(field);
        }
        ObjectNode other = reply("CheckoutRejected");
        assertThatThrownBy(() -> consumers.placed(record("CheckoutPlaced", other))).hasMessage("eventType");
        ObjectNode badId = reply("CheckoutRejected").put("checkoutId", "ZQ");
        assertThatThrownBy(() -> consumers.rejected(record("CheckoutRejected", badId))).hasMessage("checkoutId");
        verifyNoInteractions(useCase);
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }
}
