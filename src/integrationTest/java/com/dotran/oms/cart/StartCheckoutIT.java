package com.dotran.oms.cart;

import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase;
import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CartClient.Answer;
import com.dotran.oms.cart.support.CheckoutIT;
import com.dotran.oms.cart.support.TestItem;
import com.dotran.oms.core.domain.id.CustomerId;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Ordering a cart")
class StartCheckoutIT extends CheckoutIT {

    private static final Duration SOON = Duration.ofSeconds(20);

    @Autowired
    private FollowUpCheckoutsUseCase followUp;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private CheckoutRepository checkouts;
    @Autowired
    private PlatformTransactionManager manager;

    private CartClient lan;
    private TestItem tea;

    @BeforeEach
    void cart() {
        recordSends();
        lan = customer();
        tea = OTHERS.sell(TestItem.of("TRÀ?1"), "120000");
        lan.add(tea, 2);
    }

    @AfterEach
    void drop() {
        stopRecording();
    }

    private JsonNode sent(int n) {
        return json(jdbc.queryForObject("SELECT payload::text FROM sent ORDER BY n LIMIT 1 OFFSET ?", String.class, n - 1));
    }

    private void refused(ObjectNode body, int status, String code) {
        String before = everything();
        Answer answer = lan.order(body.toString());
        assertThat(answer.status()).as(answer.body()).isEqualTo(status);
        assertThat(answer.code()).isEqualTo(code);
        assertThat(everything()).as("nothing written").isEqualTo(before);
    }

    @Test
    @DisplayName("from the page to the command: the cart is locked, one row and one command as the contract has it; the re-send says the same")
    void started() throws Exception {
        TestItem milk = OTHERS.sell(tea.and("MILK"), "5000");
        TestItem toy = OTHERS.sell(TestItem.of("TOY"), "99000");
        lan.add(toy, 1);
        String line = lan.add(milk, 3).get("line.lineId");
        lan.set(line, 3, "\"ít đá 🧊\"");
        jdbc.update("UPDATE carts SET last_activity_at = now() - interval '30 minutes'");
        Answer page = lan.page();
        AtomicInteger connections = new AtomicInteger(-1);
        OTHERS.beforeStoresAnswer(() -> connections.set(((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections()));

        Answer answer = lan.order(orderOf(page).toString());
        assertThat(answer.status()).as(answer.body()).isEqualTo(202);
        assertThat(json(answer.body())).isEqualTo(json("{\"customerId\":\"" + lan.id + "\",\"cartId\":\"" + cartId(page)
                + "\",\"version\":4,\"status\":\"PLACING\",\"orders\":[],\"reasons\":[],\"repeated\":false}"));
        assertThat(connections).as("no connection is held while the services are asked").hasValue(0);
        assertThat(lan.page().<String>get("status")).isEqualTo("CHECKING_OUT");
        assertThat(lan.set(line, 4).code()).isEqualTo("CHECKOUT_IN_PROGRESS");
        assertThat(jdbc.queryForMap("SELECT c.last_activity_at = k.requested_at AS active, k.attempts, k.next_action_at = k.requested_at "
                + "+ interval '1 minute' AS next, k.customer_id FROM carts c JOIN cart_checkouts k ON k.cart_id = c.id AND k.cart_version = c.version"))
                .isEqualTo(Map.of("active", true, "attempts", 1, "next", true, "customer_id", lan.id));

        jdbc.update("UPDATE cart_checkouts SET next_action_at = now()");
        assertThat(followUp.sendAgain(() -> false)).isEqualTo(1);
        assertThat(count("outbox_events")).isZero();
        assertThat(count("sent")).isEqualTo(2);
        JsonNode command = sent(1);
        SchemaValidatorsConfig config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();
        try (InputStream schema = Files.newInputStream(Path.of("src/test/resources/contracts/events/PlaceCheckout.schema.json"))) {
            assertThat(JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(schema, config).validate(command)).isEmpty();
        }
        assertThat(command.get("customerId").textValue()).isEqualTo(lan.id.toString());
        assertThat(command.get("cartId").textValue()).isEqualTo(cartId(page).toString());
        assertThat(command.get("cartVersion").longValue()).isEqualTo(4);
        assertThat(command.get("delivery")).isEqualTo(json(DELIVERY));
        List<String> lines = page.get("stores[*].lines[*].lineId");
        assertThat(command.get("stores")).isEqualTo(json("[{\"merchantId\":\"" + tea.merchantId() + "\",\"storeId\":\"" + tea.storeId()
                + "\",\"quoteId\":\"" + QUOTE + "\",\"lines\":[{\"lineId\":\"" + lines.get(0) + "\",\"productId\":\"" + tea.productId()
                + "\",\"sku\":\"TRÀ?1\",\"quantity\":2},{\"lineId\":\"" + line + "\",\"productId\":\"" + milk.productId()
                + "\",\"sku\":\"MILK\",\"quantity\":3,\"note\":\"ít đá 🧊\"}]},{\"merchantId\":\"" + toy.merchantId() + "\",\"storeId\":\""
                + toy.storeId() + "\",\"quoteId\":\"" + QUOTE + "\",\"lines\":[{\"lineId\":\"" + lines.get(2) + "\",\"productId\":\""
                + toy.productId() + "\",\"sku\":\"TOY\",\"quantity\":1}]}]"));
        assertThat(Duration.between(Instant.parse(command.get("requestedAt").textValue()), Instant.now())).isLessThan(Duration.ofMinutes(1));
        for (String same : new String[]{"requestedAt", "delivery", "stores", "cartId", "cartVersion", "customerId"}) {
            assertThat(sent(2).get(same)).as(same).isEqualTo(command.get(same));
        }
        assertThat(sent(2).get("eventId")).isNotEqualTo(command.get("eventId"));
    }

    @Test
    @DisplayName("only its own command is sent, although another customer's is due")
    void onlyItsOwn() {
        CartClient minh = customer();
        minh.add(tea, 1);
        UUID other = startCheckout(minh).cartId().getValue();
        jdbc.update("UPDATE cart_checkouts SET next_action_at = now() - interval '1 second'");
        assertThat(lan.order(orderOf(lan.page()).toString()).status()).isEqualTo(202);
        assertThat(count("sent")).isEqualTo(1);
        assertThat(count("sent WHERE aggregate_id = '" + other + "'")).isZero();
        assertThat(count("cart_checkouts WHERE attempts = 1 AND next_action_at < now()")).as("the other one is still due").isEqualTo(1);
    }

    @Test
    @DisplayName("the same again: the first request's state, also with other quotes and digest; other delivery data are refused while it is open")
    void again() {
        ObjectNode body = orderOf(lan.page());
        lan.order(body.toString());
        String before = everything();
        ObjectNode later = body.deepCopy().put("pricesDigest", "other");
        later.withArray("quotes").removeAll().addObject().put("storeId", UUID.randomUUID().toString()).put("quoteId", UUID.randomUUID().toString());
        ((ObjectNode) later.at("/delivery/address")).put("line2", " ".repeat(300)).put("postalCode", "");
        for (ObjectNode repeat : List.of(body, later)) {
            Answer answer = lan.order(repeat.toString());
            assertThat(answer.status()).as(answer.body()).isEqualTo(202);
            assertThat(answer.<Boolean>get("repeated")).isTrue();
            assertThat(answer.<String>get("status")).isEqualTo("PLACING");
        }
        for (String field : new String[]{"/delivery/address", "/delivery"}) {
            ObjectNode other = body.deepCopy();
            ((ObjectNode) other.at(field)).put(field.equals("/delivery") ? "phone" : "ward", "9");
            assertThat(lan.order(other.toString()).code()).isEqualTo("CHECKOUT_CONTENT_CHANGED");
        }
        assertThat(lan.order(body.deepCopy().put("version", 9).toString()).code()).isEqualTo("CHECKOUT_IN_PROGRESS");
        assertThat(lan.order(body.deepCopy().put("cartId", UUID.randomUUID().toString()).toString()).code()).isEqualTo("CHECKOUT_IN_PROGRESS");
        assertThat(everything()).isEqualTo(before);
    }

    @Test
    @DisplayName("refused by order-service: the old request gives the old answer, whatever its address; the reopened cart is ordered as a new one")
    void refusedByOrderService() {
        ObjectNode body = orderOf(lan.page());
        UUID cart = UUID.fromString(body.get("cartId").textValue());
        lan.order(body.toString());
        ObjectNode reply = reply("CheckoutRejected", lan.id, cart, 1);
        reply.putArray("reasons").addObject().put("storeId", tea.storeId().toString()).put("code", "DELIVERY_FEE_CHANGED")
                .putObject("deliveryFee").put("amount", 25000.00).put("currency", "VND");
        publish("CheckoutRejected", cart, reply);
        await("the refusal", SOON, () -> cartStatus(lan).equals("ACTIVE2"));

        String state = "{\"customerId\":\"" + lan.id + "\",\"cartId\":\"" + cart + "\",\"version\":1,\"status\":\"REJECTED\",\"orders\":[],"
                + "\"reasons\":[{\"storeId\":\"" + tea.storeId()
                + "\",\"code\":\"DELIVERY_FEE_CHANGED\",\"deliveryFee\":{\"amount\":25000,\"currency\":\"VND\"}}]";
        ((ObjectNode) body.get("delivery")).put("phone", "9");
        assertThat(lan.order(body.toString()).body()).isEqualToIgnoringWhitespace(state + ",\"repeated\":true}");
        assertThat(lan.checkout().body()).isEqualToIgnoringWhitespace(state + "}");
        assertThat(cartStatus(lan)).isEqualTo("ACTIVE2");

        Answer next = lan.order(orderOf(lan.page()).toString());
        assertThat(next.<Boolean>get("repeated")).as(next.body()).isFalse();
        assertThat(lan.checkout().<Integer>get("version")).as("the newest of two").isEqualTo(2);
        assertThat(count("cart_checkouts")).isEqualTo(2);
        assertThat(count("sent")).isEqualTo(2);
    }

    @Test
    @DisplayName("ordered: the old request finds its orders although the cart is closed, also when a new cart is there")
    void placed() {
        ObjectNode body = orderOf(lan.page());
        UUID cart = UUID.fromString(body.get("cartId").textValue());
        lan.order(body.toString());
        ObjectNode reply = reply("CheckoutPlaced", lan.id, cart, 1);
        reply.putArray("orders").addObject().put("orderId", UUID.randomUUID().toString()).put("merchantId", tea.merchantId().toString())
                .put("storeId", tea.storeId().toString()).put("orderNumber", "HN_Q1-261227-1");
        publish("CheckoutPlaced", cart, reply);
        await("the orders", SOON, () -> cartStatus(lan).equals("CHECKED_OUT1"));
        lan.add(tea, 1);
        for (Answer answer : new Answer[]{lan.order(body.toString()), lan.checkout()}) {
            assertThat(answer.<String>get("status")).as(answer.body()).isEqualTo("PLACED");
            assertThat(json(answer.body()).get("orders")).isEqualTo(reply.get("orders"));
        }
        assertThat(count("sent")).isEqualTo(1);
    }

    @Test
    @DisplayName("each refusal writes nothing")
    void refusals() {
        ObjectNode body = orderOf(lan.page());
        refused(body.deepCopy().put("version", 2), 409, "CART_CHANGED");
        refused(body.deepCopy().put("cartId", UUID.randomUUID().toString()), 409, "CART_CHANGED");
        ObjectNode quotes = body.deepCopy();
        quotes.withArray("quotes").addObject().put("storeId", UUID.randomUUID().toString()).put("quoteId", QUOTE);
        refused(quotes, 400, "VALIDATION_FAILED");
        refused(body.deepCopy().putNull("pricesDigest"), 409, "PRICES_CHANGED");
        OTHERS.sell(tea, "130000");
        refused(body, 409, "PRICES_CHANGED");
        OTHERS.sell(tea, "120000");
        OTHERS.stock(tea, 1);
        refused(body, 409, "CHECKOUT_BLOCKED");
        OTHERS.storesDown(true);
        refused(body, 409, "CHECKOUT_BLOCKED");
        OTHERS.stock(tea, 99);
        refused(body, 503, "PRICE_UNKNOWN");
        OTHERS.storesDown(false);
        OTHERS.inventoryDown(true);
        assertThat(lan.order(body.toString()).status()).as("unknown stock does not block").isEqualTo(202);
    }

    @Test
    @DisplayName("another customer's cart: as one that does not exist")
    void anotherCustomer() {
        ObjectNode body = orderOf(lan.page());
        CartClient minh = customer();
        minh.add(tea, 1);
        assertThat(minh.order(body.toString()).code()).isEqualTo("CART_CHANGED");
        lan.order(body.toString());
        assertThat(minh.order(body.toString()).code()).isEqualTo("CART_CHANGED");
        assertThat(json(minh.checkout().body()).get("status").isNull()).isTrue();
        assertThat(minh.checkout().<String>get("customerId")).as("whose answer this is").isEqualTo(minh.id.toString());
        assertThat(count("sent")).isEqualTo(1);
    }

    @Test
    @DisplayName("past its 7 days: refused, and the cart is closed for good")
    void overdue() {
        ObjectNode body = orderOf(lan.page());
        jdbc.update("UPDATE carts SET last_activity_at = now() - interval '168 hours'");
        assertThat(lan.order(body.toString()).code()).isEqualTo("CART_CHANGED");
        assertThat(cartStatus(lan)).isEqualTo("ABANDONED1");
        assertThat(count("cart_checkouts")).isZero();
    }

    @Test
    @DisplayName("a failure of the first send leaves nothing behind; the same request works afterwards")
    void sendFails() {
        ObjectNode body = orderOf(lan.page());
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT ck_test CHECK (false)");
        String before = everything();
        try {
            assertThat(lan.order(body.toString()).status()).isEqualTo(500);
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT ck_test");
        }
        assertThat(everything()).isEqualTo(before);
        assertThat(lan.order(body.toString()).<Boolean>get("repeated")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {29, 31})
    @DisplayName("GET tells of a decided checkout for 30 days, and of an open one whatever its age")
    void kept(int days) {
        assertThat(json(lan.checkout().body())).isEqualTo(json("{\"customerId\":\"" + lan.id
                + "\",\"cartId\":null,\"version\":null,\"status\":null,\"orders\":[],\"reasons\":[]}"));
        lan.order(orderOf(lan.page()).toString());
        jdbc.update("UPDATE cart_checkouts SET requested_at = now() - interval '40 days'");
        assertThat(lan.checkout().<String>get("status")).isEqualTo("PLACING");
        jdbc.update("UPDATE cart_checkouts SET status = 'REJECTED', content = NULL, next_action_at = NULL, checkout_id = cart_id, reasons = '[]', "
                + "decided_at = now() - ? * interval '1 day'", days);
        assertThat(json(lan.checkout().body()).get("status").isNull()).isEqualTo(days == 31);
    }

    @Test
    @DisplayName("GET reads the newest one through its index")
    void index() {
        jdbc.update("INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at, closed_at) SELECT gen_random_uuid(), "
                + "gen_random_uuid(), 'CHECKED_OUT', 1, now(), now(), now() FROM generate_series(1, 5000)");
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, requested_at, checkout_id, orders, decided_at) "
                + "SELECT id, 1, customer_id, 'PLACED', now(), id, '[]', now() FROM carts WHERE status = 'CHECKED_OUT'");
        jdbc.execute("ANALYZE cart_checkouts");
        // Postgres's own counters; they can still hold earlier scans of this connection, so before and after.
        String scans = "SELECT pg_stat_get_xact_numscans(?::regclass)";
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            long index = jdbc.queryForObject(scans, Long.class, "ix_cart_checkouts_newest");
            long whole = jdbc.queryForObject(scans, Long.class, "cart_checkouts");
            assertThat(checkouts.newest(CustomerId.of(lan.id))).isEmpty();
            assertThat(jdbc.queryForObject(scans, Long.class, "ix_cart_checkouts_newest")).isEqualTo(index + 1);
            assertThat(jdbc.queryForObject(scans, Long.class, "cart_checkouts")).as("the whole table").isEqualTo(whole);
        });
    }
}
