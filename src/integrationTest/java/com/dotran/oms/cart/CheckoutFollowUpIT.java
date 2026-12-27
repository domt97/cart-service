package com.dotran.oms.cart;

import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomes;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.scheduling.CheckoutJob;
import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import com.dotran.oms.core.logging.MdcScope;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@DisplayName("A checkout without an outcome")
class CheckoutFollowUpIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STORE = "\"0f8a6f6e-2f0c-4c55-9d0b-3a3f4f3c2b1a\"";
    /** As the checkout will store it, with a field that this version does not know. */
    private static final String CONTENT = "{\"delivery\":{\"address\":{\"line1\":\"12 Phố Hàng Bông\",\"ward\":\"Hoàn Kiếm\",\"city\":\"Hà Nội\","
            + "\"country\":\"VN\"},\"recipientName\":\"Nguyễn Thị \\\"Lan\\\"\",\"phone\":\"+84 912 345 678\"},\"stores\":[{\"merchantId\":" + STORE
            + ",\"storeId\":" + STORE + ",\"quoteId\":" + STORE + ",\"later\":[1.50],\"lines\":[{\"lineId\":" + STORE + ",\"productId\":" + STORE
            + ",\"sku\":\"TRÀ?1\",\"quantity\":2,\"note\":\"ít đá 🧊\"}]}]}";

    @Autowired
    private FollowUpCheckoutsUseCase followUp;
    @Autowired
    private CheckoutRepository checkouts;
    @Autowired
    private CheckoutOutcomes outcomes;
    @Autowired
    private CartMetrics metrics;
    @Autowired
    private MeterRegistry registry;
    @Autowired
    private PlatformTransactionManager manager;
    @Autowired
    private DataSource dataSource;

    /** Keeps what Debezium would read from the log: the table itself is empty after each commit. */
    @BeforeEach
    void recordSends() {
        jdbc.execute("CREATE TABLE sent (n serial, id uuid, customer_id uuid, aggregate_type text, aggregate_id uuid, event_type text, "
                + "payload jsonb, correlation_context jsonb)");
        jdbc.execute("CREATE FUNCTION record_sent() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO sent (id, customer_id, "
                + "aggregate_type, aggregate_id, event_type, payload, correlation_context) VALUES (NEW.id, NEW.customer_id, "
                + "NEW.aggregate_type, NEW.aggregate_id, NEW.event_type, NEW.payload, NEW.correlation_context); RETURN NULL; END $$");
        jdbc.execute("CREATE TRIGGER record_sent AFTER INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION record_sent()");
    }

    @AfterEach
    void drop() {
        jdbc.execute("DROP TRIGGER record_sent ON outbox_events");
        jdbc.execute("DROP FUNCTION record_sent()");
        jdbc.execute("DROP TABLE sent");
    }

    private CheckoutJob job() {
        return new CheckoutJob(followUp, outcomes, metrics, Clock.systemUTC());
    }

    /** This many carts being ordered, all due, first sent this long ago. */
    private void open(int count, String age) {
        jdbc.update("INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) SELECT gen_random_uuid(), "
                + "gen_random_uuid(), 'CHECKING_OUT', 1, now(), now() FROM generate_series(1, ?)", count);
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, content, requested_at, attempts, next_action_at) "
                + "SELECT id, version, customer_id, 'PLACING', ?::jsonb, now() - ?::interval, 1, now() - interval '1 second' FROM carts c "
                + "WHERE NOT EXISTS (SELECT 1 FROM cart_checkouts k WHERE k.cart_id = c.id)", CONTENT, age);
    }

    private int count(String what) {
        return jdbc.queryForObject("SELECT count(*) FROM " + what, Integer.class);
    }

    private int sendAgain() {
        return followUp.sendAgain(() -> false);
    }

    private static ObjectNode answer(String status) {
        ObjectNode answer = JSON.createObjectNode().put("status", status).put("checkoutId", UUID.randomUUID().toString());
        answer.putArray("orders");
        answer.putArray("reasons");
        if (status.equals("PLACED")) {
            answer.withArray("orders").addObject().put("orderId", UUID.randomUUID().toString()).put("merchantId", UUID.randomUUID().toString())
                    .put("storeId", UUID.randomUUID().toString()).put("orderNumber", "HN_Q1-261227-1");
        } else if (!status.equals("PENDING")) {
            answer.withArray("reasons").addObject().put("code", status.equals("REJECTED") ? "STORE_CLOSED" : status);
        }
        return answer;
    }

    @ParameterizedTest(name = "first sent {0} ago: next after {1}")
    @CsvSource({"1 minute, 2", "1 minute 50 seconds, 2", "2 minutes, 4", "3 minutes 50 seconds, 4", "4 minutes, 11", "5 minutes, 11",
            "10 minutes 55 seconds, 11"})
    @DisplayName("is sent again after 1, 2 and 4 minutes; marks that were missed are left out")
    void schedule(String age, int next) {
        open(1, age);
        assertThat(sendAgain()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT attempts, next_action_at = requested_at + ? * interval '1 minute' AS next FROM cart_checkouts", next))
                .containsEntry("attempts", 2).containsEntry("next", true);
        assertThat(sendAgain()).as("not due any more").isZero();
        assertThat(count("sent")).isEqualTo(1);
        assertThat(followUp.nextToAsk()).as("too young to be asked for").isEmpty();
    }

    @Test
    @DisplayName("is not sent before it is due, and from 11 minutes on it is asked for instead")
    void notSent() {
        open(1, "50 seconds");
        jdbc.update("UPDATE cart_checkouts SET next_action_at = requested_at + interval '1 minute'");
        assertThat(sendAgain()).isZero();
        jdbc.update("UPDATE cart_checkouts SET requested_at = now() - interval '11 minutes', next_action_at = now()");
        assertThat(sendAgain()).isZero();
        assertThat(followUp.nextToAsk()).isPresent();
        assertThat(count("sent")).isZero();
    }

    @ParameterizedTest(name = "{0} old: again in {1}")
    @CsvSource({"11 minutes, 60", "14 minutes 50 seconds, 60", "15 minutes, 300", "9 hours, 300"})
    @DisplayName("is asked for every minute, and every 5 minutes from a quarter of an hour on; nothing else changes")
    void askedAgain(String age, int seconds) {
        open(1, age);
        CheckoutKey key = followUp.nextToAsk().orElseThrow();
        assertThat(jdbc.queryForMap("SELECT customer_id, cart_id, cart_version, attempts FROM cart_checkouts"))
                .containsEntry("customer_id", key.customerId().getValue()).containsEntry("cart_id", key.cartId().getValue())
                .containsEntry("cart_version", key.cartVersion()).containsEntry("attempts", 1);
        assertThat(jdbc.queryForObject("SELECT EXTRACT(EPOCH FROM next_action_at - now()) FROM cart_checkouts", Double.class))
                .isCloseTo(seconds, within(5.0));
        assertThat(followUp.nextToAsk()).isEmpty();
    }

    @Test
    @DisplayName("the command says the same each time, as the contract has it, under a new id; the outbox stays empty")
    void command() throws Exception {
        open(1, "1 minute");
        try (MdcScope mdc = MdcScope.open()) {
            mdc.put("requestId", "run-1");
            sendAgain();
        }
        jdbc.update("UPDATE cart_checkouts SET next_action_at = now()");
        // Another time zone of the session must not show in the times.
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL TIME ZONE 'Asia/Kathmandu'");
            assertThat(checkouts.sendDue(50)).isEqualTo(1);
        });
        assertThat(count("outbox_events")).isZero();

        Map<String, Object> checkout = jdbc.queryForMap("SELECT * FROM cart_checkouts");
        List<Map<String, Object>> sent = jdbc.queryForList("SELECT id, customer_id, aggregate_type, aggregate_id, event_type, "
                + "payload::text AS payload, correlation_context::text AS context FROM sent ORDER BY n");
        assertThat(sent).hasSize(2).allSatisfy(row -> assertThat(row).containsEntry("aggregate_type", "Checkout")
                .containsEntry("event_type", "PlaceCheckout").containsEntry("aggregate_id", checkout.get("cart_id"))
                .containsEntry("customer_id", checkout.get("customer_id")));
        assertThat(sent.get(0)).containsEntry("context", "{\"requestId\": \"run-1\"}");
        SchemaValidatorsConfig config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();
        Instant requestedAt = jdbc.queryForObject("SELECT requested_at FROM cart_checkouts", OffsetDateTime.class).toInstant();
        for (Map<String, Object> row : sent) {
            JsonNode payload = JSON.readTree((String) row.get("payload"));
            try (InputStream schema = Files.newInputStream(Path.of("src/test/resources/contracts/events/PlaceCheckout.schema.json"))) {
                assertThat(JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(schema, config).validate(payload)).isEmpty();
            }
            assertThat(payload.get("eventId").asText()).isEqualTo(row.get("id").toString());
            assertThat(payload.get("customerId").asText()).isEqualTo(checkout.get("customer_id").toString());
            assertThat(payload.get("cartId").asText()).isEqualTo(checkout.get("cart_id").toString());
            assertThat(payload.get("cartVersion").longValue()).isEqualTo(1);
            assertThat(payload.get("requestedAt").asText()).endsWith("Z");
            assertThat(Instant.parse(payload.get("requestedAt").asText())).isEqualTo(requestedAt);
            assertThat(Instant.parse(payload.get("occurredAt").asText())).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
            JsonNode content = JSON.readTree(CONTENT);
            assertThat(payload.get("delivery")).isEqualTo(content.get("delivery"));
            assertThat(payload.get("stores")).isEqualTo(content.get("stores"));
        }
        assertThat(sent.get(0).get("id")).isNotEqualTo(sent.get(1).get("id"));
        assertThat(JSON.readTree((String) sent.get(0).get("payload")).get("requestedAt"))
                .isEqualTo(JSON.readTree((String) sent.get(1).get("payload")).get("requestedAt"));
    }

    @Test
    @DisplayName("several instances share the due ones: each is sent once, over several batches, and nobody waits")
    void shared() {
        open(130, "2 minutes");
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            assertThat(checkouts.sendDue(50)).isEqualTo(50);
            assertThat(CompletableFuture.supplyAsync(this::sendAgain).orTimeout(5, TimeUnit.SECONDS).join()).isEqualTo(80);
        });
        assertThat(count("sent")).isEqualTo(130);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT aggregate_id) FROM sent", Integer.class)).isEqualTo(130);
        assertThat(sendAgain()).isZero();
    }

    @Test
    @DisplayName("two instances never ask for the same one, and the second does not wait for the first")
    void sharedQuestions() {
        open(2, "20 minutes");
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            CheckoutKey first = checkouts.takeNextToAsk().orElseThrow();
            CheckoutKey second = CompletableFuture.supplyAsync(followUp::nextToAsk).orTimeout(5, TimeUnit.SECONDS).join().orElseThrow();
            assertThat(second.cartId()).isNotEqualTo(first.cartId());
            assertThat(CompletableFuture.supplyAsync(followUp::nextToAsk).orTimeout(5, TimeUnit.SECONDS).join()).isEmpty();
        });
    }

    @Test
    @DisplayName("an outcome that is applied at the same time: the sender leaves the checkout alone")
    void outcomeMeanwhile() throws Exception {
        open(1, "2 minutes");
        try (Connection outcome = otherTransaction()) {
            update(outcome, "UPDATE carts SET status = 'ACTIVE', version = version + 1");
            update(outcome, "UPDATE cart_checkouts SET status = 'REJECTED', content = NULL, next_action_at = NULL, checkout_id = cart_id, "
                    + "reasons = '[]', decided_at = now()");
            assertThat(sendAgain()).isZero();
            outcome.commit();
        }
        assertThat(sendAgain()).isZero();
        assertThat(count("sent")).isZero();
    }

    @ParameterizedTest
    @CsvSource({"PLACED, CHECKED_OUT1 PLACED", "REJECTED, ACTIVE2 REJECTED", "STALE, ACTIVE2 REJECTED", "EXPIRED, ACTIVE2 REJECTED",
            "PENDING, CHECKING_OUT1 PLACING"})
    @DisplayName("order-service's answer ends it, for the customer too; while it is pending the cart stays locked")
    void asked(String status, String state) {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("TEA"), "1000");
        lan.add(tea, 2);
        CheckoutKey key = startCheckout(lan);
        jdbc.update("UPDATE cart_checkouts SET requested_at = now() - interval '11 minutes', next_action_at = now()");
        AtomicInteger connections = new AtomicInteger(-1);
        OTHERS.orderAnswers(asked -> {
            connections.set(((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections());
            return answer(status);
        });
        job().run();
        assertThat(OTHERS.asked).containsExactly(lan.id + " " + key.cartId().getValue() + " 1");
        assertThat(connections).as("no connection is held during the call").hasValue(0);
        assertThat(jdbc.queryForObject("SELECT c.status || c.version || ' ' || k.status FROM carts c JOIN cart_checkouts k ON k.cart_id = c.id",
                String.class)).isEqualTo(state);
        assertThat(lan.add(tea, 1).status()).isEqualTo(status.equals("PENDING") ? 409 : 200);
        assertThat(lan.page().counts()).isEqualTo(switch (status) {
            case "PLACED" -> "1/1/1";
            case "PENDING" -> "1/2/1";
            default -> "3/3/1";
        });
    }

    @Test
    @DisplayName("without an answer nothing opens: a run tries one, the next run another; then all are asked for in one run")
    void orderServiceDown() {
        open(3, "3 hours");
        job().run();
        job().run();
        assertThat(OTHERS.asked).hasSize(2).doesNotHaveDuplicates();
        assertThat(count("cart_checkouts WHERE status = 'PLACING'")).isEqualTo(3);
        assertThat(count("carts WHERE status = 'CHECKING_OUT'")).isEqualTo(3);

        OTHERS.orderAnswers(key -> answer("EXPIRED"));
        jdbc.update("UPDATE cart_checkouts SET next_action_at = now()");
        job().run();
        assertThat(count("carts WHERE status = 'ACTIVE' AND version = 2")).isEqualTo(3);
        assertThat(count("sent")).as("too old to be sent").isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"sent", "stored"})
    @DisplayName("a command that cannot be sent does not stop the questions, and an answer that cannot be stored is asked for again")
    void failures(String what) {
        open(1, "2 minutes");
        open(1, "20 minutes");
        OTHERS.orderAnswers(key -> answer("EXPIRED"));
        boolean sent = what.equals("sent");
        String table = sent ? "outbox_events" : "cart_checkouts";
        String step = sent ? "SEND_AGAIN" : "ASK";
        double before = registry.counter("cart.job.failures", "step", step).count();
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT ck_test CHECK (" + (sent ? "false" : "status <> 'REJECTED'") + ")");
        try {
            job().run();
        } finally {
            jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT ck_test");
        }
        assertThat(registry.counter("cart.job.failures", "step", step).count() - before).isEqualTo(1);
        assertThat(count("sent")).isEqualTo(sent ? 0 : 1);
        assertThat(count("carts WHERE status = 'ACTIVE'")).isEqualTo(sent ? 1 : 0);
        assertThat(count("cart_checkouts WHERE attempts = 2")).as("a failed send is still due").isEqualTo(sent ? 0 : 1);

        jdbc.update("UPDATE cart_checkouts SET next_action_at = now() WHERE status = 'PLACING' AND requested_at < now() - interval '11 minutes'");
        job().run();
        assertThat(count("sent")).isEqualTo(1);
        assertThat(count("carts WHERE status = 'ACTIVE' AND version = 2")).isEqualTo(1);
    }

    @Test
    @DisplayName("the gauge: the age of the oldest one, also of a cart that is locked without an open checkout; 0 without any")
    void oldest() {
        assertThat(checkouts.oldestOpenSeconds()).isZero();
        open(1, "20 minutes");
        open(1, "2 minutes");
        assertThat(checkouts.oldestOpenSeconds()).isCloseTo(1200, within(10.0));
        jdbc.update("INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) "
                + "VALUES (gen_random_uuid(), gen_random_uuid(), 'CHECKING_OUT', 1, now() - interval '1 hour', now())");
        assertThat(checkouts.oldestOpenSeconds()).isCloseTo(3600, within(10.0));
        jdbc.update("UPDATE carts SET status = 'ACTIVE'");
        assertThat(checkouts.oldestOpenSeconds()).as("an open checkout counts by itself").isCloseTo(1200, within(10.0));
    }
}
