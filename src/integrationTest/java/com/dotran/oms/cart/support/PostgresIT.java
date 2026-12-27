package com.dotran.oms.cart.support;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Base of the integration tests: the whole application on random ports against one Postgres 16 container for the run,
 * with Flyway V1..Vn in schema {@code cart}, which does not exist before the first start. Each call commits; the tables
 * are emptied before each test. {@link TokenIssuer} stands in for Keycloak, {@link OtherServices} for the services it calls.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        // The tests call the jobs themselves.
        "app.housekeeping.enabled=false", "app.housekeeping.gauge-interval=PT1H",
        "app.checkout.job.enabled=false",
        // On only in KafkaIT.
        "app.checkout.replies.enabled=false"
})
public abstract class PostgresIT {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("cart")
            .withUsername("postgres")
            .withPassword("postgres");

    protected static final TokenIssuer ISSUER = new TokenIssuer();
    protected static final OtherServices OTHERS = new OtherServices();

    static {
        POSTGRES.start(); // once per JVM; Testcontainers' Ryuk stops it
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        String url = POSTGRES.getJdbcUrl();
        registry.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=cart");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("oms.security.issuer-uri", ISSUER::issuer);
        registry.add("oms.security.jwk-set-uri", () -> ISSUER.issuer() + "/certs");
        registry.add("app.clients.stores.base-url", OTHERS::url);
        registry.add("app.clients.inventory.base-url", OTHERS::url);
        registry.add("app.clients.order.base-url", OTHERS::url);
        registry.add("app.clients.service-token.uri", () -> OTHERS.url() + "/token");
        registry.add("app.clients.service-token.client-secret", () -> "ZQSECRET");
    }

    @Autowired
    protected JdbcTemplate jdbc;

    @LocalServerPort
    protected int serverPort;

    /** Freezes the database process: connections stay open and nothing answers, like a dead network. */
    protected static void freeze() {
        POSTGRES.getDockerClient().pauseContainerCmd(POSTGRES.getContainerId()).exec();
    }

    protected static void unfreeze() {
        POSTGRES.getDockerClient().unpauseContainerCmd(POSTGRES.getContainerId()).exec();
    }

    protected static void whileFrozen(Runnable work) {
        freeze();
        try {
            work.run();
        } finally {
            unfreeze();
        }
    }

    /** A connection of its own, for the other side of a race; the caller commits and closes it. */
    protected static Connection otherTransaction() {
        try {
            Connection other = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
            other.setSchema("cart");
            other.setAutoCommit(false);
            return other;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The same server, another schema: for a test that runs the migrations itself. */
    protected static DriverManagerDataSource schema(String name) {
        DriverManagerDataSource source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword());
        source.setSchema(name);
        return source;
    }

    /** The customer's cart is being ordered, without the rest of a checkout. */
    protected void startOrdering(CartClient customer) {
        assertThat(jdbc.update("UPDATE carts SET status = 'CHECKING_OUT' WHERE customer_id = ? AND status = 'ACTIVE'", customer.id))
                .isEqualTo(1);
    }

    /** The cart is being ordered, with everything stored that belongs to it; {@code content} stands for the command. */
    protected CheckoutKey startCheckout(CartClient customer) {
        startOrdering(customer);
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, content, requested_at, attempts, next_action_at) "
                + "SELECT id, version, customer_id, 'PLACING', '{\"delivery\":{\"phone\":\"ZQPHONE\"},\"stores\":[]}', now(), 1, "
                + "now() + interval '1 minute' FROM carts WHERE customer_id = ? AND status = 'CHECKING_OUT'", customer.id);
        return jdbc.queryForObject("SELECT id, version FROM carts WHERE customer_id = ? AND status = 'CHECKING_OUT'", (row, n) ->
                new CheckoutKey(CustomerId.of(customer.id), CartId.of(row.getObject("id", UUID.class)), row.getLong("version")), customer.id);
    }

    /** Keeps in table {@code sent} what Debezium would read from the log: the outbox itself is empty after each commit. */
    protected void recordSends() {
        jdbc.execute("CREATE TABLE sent (n serial, id uuid, customer_id uuid, aggregate_type text, aggregate_id uuid, event_type text, "
                + "payload jsonb, correlation_context jsonb)");
        jdbc.execute("CREATE FUNCTION record_sent() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO sent (id, customer_id, "
                + "aggregate_type, aggregate_id, event_type, payload, correlation_context) VALUES (NEW.id, NEW.customer_id, "
                + "NEW.aggregate_type, NEW.aggregate_id, NEW.event_type, NEW.payload, NEW.correlation_context); RETURN NULL; END $$");
        jdbc.execute("CREATE TRIGGER record_sent AFTER INSERT ON outbox_events FOR EACH ROW EXECUTE FUNCTION record_sent()");
    }

    protected void stopRecording() {
        jdbc.execute("DROP TRIGGER record_sent ON outbox_events");
        jdbc.execute("DROP FUNCTION record_sent()");
        jdbc.execute("DROP TABLE sent");
    }

    protected static int update(Connection other, String sql, Object... args) throws SQLException {
        try (PreparedStatement statement = other.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement.executeUpdate();
        }
    }

    /** Until this many statements of the service wait for a lock. */
    protected void awaitWaiting(int statements) {
        for (int i = 0; i < 200; i++) {
            Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = 'cart' "
                    + "AND wait_event_type = 'Lock'", Integer.class);
            if (waiting != null && waiting >= statements) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("nobody waits for a lock");
    }

    protected CartClient customer() {
        UUID id = UUID.randomUUID();
        return new CartClient(id, ISSUER.tokenFor(id.toString()), serverPort);
    }

    @BeforeEach
    void reset() {
        OTHERS.reset();
        jdbc.execute("TRUNCATE TABLE carts, cart_lines, cart_add_keys, cart_checkouts, outbox_events");
    }
}
