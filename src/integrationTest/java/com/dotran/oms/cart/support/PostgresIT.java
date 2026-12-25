package com.dotran.oms.cart.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;


/**
 * Base of the integration tests: the whole application on random ports against one Postgres 16 container for the run,
 * with Flyway V1..Vn in schema {@code cart}, which does not exist before the first start. Each call commits; the tables
 * are emptied before each test. {@link TokenIssuer} stands in for Keycloak.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0"
})
public abstract class PostgresIT {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("cart")
            .withUsername("postgres")
            .withPassword("postgres");

    protected static final TokenIssuer ISSUER = new TokenIssuer();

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

    @BeforeEach
    void truncate() {
        jdbc.execute("TRUNCATE TABLE carts, cart_lines, cart_add_keys");
    }
}
