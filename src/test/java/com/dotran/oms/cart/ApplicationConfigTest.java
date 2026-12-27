package com.dotran.oms.cart;

import com.dotran.oms.core.security.OmsSecurityProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.Environment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The committed application.yaml, loaded the way Spring Boot loads it (no beans). Checked in {@code ./gradlew test}
 * because the integration job is not a required check: a typo here could open an endpoint or put a body or a
 * token into a log.
 */
@DisplayName("application.yaml")
class ApplicationConfigTest {

    /** Loggers that print bodies, arguments, bound values or headers below INFO; each must stay pinned at INFO. */
    private static final String[] PINNED = {
            "org.springframework.web.servlet.mvc.method.annotation",
            "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver",
            "org.springframework.http",
            "org.springframework.web.HttpLogging",
            "org.springframework.web.method.HandlerMethod",
            "org.springframework.web.servlet.DispatcherServlet",
            "org.springframework.security.web",
            "org.springframework.jdbc",
            "org.postgresql",
            "org.springframework.kafka",
            "org.springframework.messaging",
            "org.apache.kafka",
            "org.apache.tomcat",
            "org.apache.catalina",
            "org.apache.coyote"
    };

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    private void assertProperties(Map<String, String> expected, String... extra) {
        runner.withPropertyValues(extra).run(context -> {
            Environment env = context.getEnvironment();
            expected.forEach((name, value) -> assertThat(env.getProperty(name)).as(name).isEqualTo(value));
        });
    }

    private OmsSecurityProperties security(String... extra) {
        OmsSecurityProperties[] props = new OmsSecurityProperties[1];
        runner.withPropertyValues(extra).run(context -> props[0] =
                Binder.get(context.getEnvironment()).bind("oms.security", OmsSecurityProperties.class).get());
        return props[0];
    }

    @Test
    @DisplayName("name, ports, graceful shutdown, no forwarded headers; actuator health and metrics only")
    void serverAndManagement() {
        assertProperties(Map.of("spring.application.name", "cart-service", "server.port", "8108",
                "management.server.port", "9108", "management.endpoints.web.exposure.include", "health,metrics",
                "server.shutdown", "graceful", "server.forward-headers-strategy", "none"));
    }

    @Test
    @DisplayName("no oms-core core profile; API docs only in localdev, on the path oms-core opens")
    void docs() {
        assertProperties(Map.of("springdoc.api-docs.enabled", "false", "springdoc.swagger-ui.enabled", "false",
                "springdoc.api-docs.path", "/api-docs"));
        assertProperties(Map.of("springdoc.api-docs.enabled", "true", "springdoc.swagger-ui.enabled", "true"),
                "spring.profiles.active=localdev");
        runner.run(context -> {
            assertThat(context.getEnvironment().getProperty("spring.profiles.include")).isNull();
            assertThat(context.getEnvironment().getProperty("aws.region")).isNull();
        });
    }

    @Test
    @DisplayName("no log of parameters or bodies, also in localdev; the database never quotes a row; 503 after 3 s")
    void personalData() {
        Map<String, String> expected = Map.of("app.logging.http.enabled", "false",
                "spring.mvc.log-request-details", "false",
                "spring.mvc.formcontent.filter.enabled", "false",
                "spring.jackson.parser.include-source-in-location", "false",
                "spring.datasource.hikari.data-source-properties.logServerErrorDetail", "false",
                "spring.datasource.hikari.data-source-properties.socketTimeout", "15",
                "spring.datasource.hikari.connection-timeout", "3000",
                "spring.datasource.hikari.validation-timeout", "2000");
        assertProperties(expected);
        assertProperties(expected, "spring.profiles.active=localdev");
        runner.run(context -> assertThat(context.getEnvironment().getProperty("spring.flyway.url"))
                .as("Flyway uses the application DataSource").isNull());
    }

    @Test
    @DisplayName("the service token: a fetch is shorter than an add's time, then a pause; one client name")
    void serviceToken() {
        assertProperties(Map.of("app.clients.service-token.client-id", "cart-service",
                "app.clients.service-token.call-timeout", "PT1S", "app.clients.service-token.retry-pause", "PT5S",
                "app.clients.service-token.connect-timeout", "PT0.5S", "app.clients.stores.connect-timeout", "PT0.5S",
                "app.clients.inventory.connect-timeout", "PT0.5S", "app.clients.order.connect-timeout", "PT0.5S"));
    }

    @Test
    @DisplayName("the jobs are on, with a thread each and one for the gauges, and a running question has 22 s to end")
    void housekeeping() {
        assertProperties(Map.of("app.housekeeping.enabled", "true", "app.housekeeping.interval", "PT5M",
                "app.housekeeping.gauge-interval", "PT1M", "spring.task.scheduling.pool.size", "3",
                "spring.task.scheduling.shutdown.await-termination", "true",
                "spring.task.scheduling.shutdown.await-termination-period", "22s",
                "app.checkout.job.enabled", "true", "app.checkout.job.interval", "PT10S"));
        assertProperties(Map.of("app.checkout.job.enabled", "true", "app.clients.order.base-url", "http://localhost:8068"),
                "spring.profiles.active=localdev");
        assertProperties(Map.of("app.checkout.job.enabled", "false"), "CHECKOUT_JOB_ENABLED=false");
        assertProperties(Map.of("app.checkout.enabled", "false"));
        assertProperties(Map.of("app.housekeeping.enabled", "false"), "HOUSEKEEPING_ENABLED=false");
    }

    @Test
    @DisplayName("order-service's answers are read, also in localdev; the pool has room for the listeners and the jobs")
    void replies() {
        Map<String, String> expected = Map.of("app.checkout.replies.enabled", "true", "app.kafka.dlt-replicas", "1",
                "spring.kafka.consumer.auto-offset-reset", "earliest", "spring.kafka.bootstrap-servers", "localhost:9092",
                "spring.kafka.admin.operation-timeout", "10s", "spring.datasource.hikari.maximum-pool-size", "14");
        assertProperties(expected);
        assertProperties(expected, "spring.profiles.active=localdev");
        assertProperties(Map.of("app.checkout.replies.enabled", "false", "spring.kafka.bootstrap-servers", "kafka:29092",
                        "app.kafka.dlt-replicas", "3"),
                "CHECKOUT_REPLIES_ENABLED=false", "KAFKA_BOOTSTRAP_SERVERS=kafka:29092", "KAFKA_DLT_REPLICAS=3");
    }

    @Test
    @DisplayName("every body-, value- or header-printing logger is pinned at INFO, also in localdev")
    void pins() {
        for (String profile : new String[]{"default", "localdev"}) {
            runner.withPropertyValues("spring.profiles.active=" + profile).run(context -> {
                Map<String, String> levels = Binder.get(context.getEnvironment())
                        .bind("logging.level", Bindable.mapOf(String.class, String.class)).get();
                for (String logger : PINNED) {
                    assertThat(levels).as(logger).containsEntry(logger, "INFO");
                }
            });
        }
    }

    @Test
    @DisplayName("oms.security: /v1 and /internal ENFORCE, no open path, no public docs; localdev opens only the docs")
    void securitySettings() {
        OmsSecurityProperties committed = security("OMS_SECURITY_ISSUER_URI=http://idp/realms/oms",
                "OMS_SECURITY_JWK_SET_URI=http://idp/realms/oms/certs");
        assertThat(committed.isPublicDocs()).isFalse();
        assertThat(committed.getIssuerUri()).isEqualTo("http://idp/realms/oms");
        OmsSecurityProperties localdev = security("spring.profiles.active=localdev");
        assertThat(localdev.isPublicDocs()).isTrue();
        assertThat(localdev.getIssuerUri()).isEqualTo("http://localhost:8180/realms/oms");
        for (OmsSecurityProperties p : new OmsSecurityProperties[]{committed, localdev}) {
            assertThat(p.getV1Mode()).isEqualTo(OmsSecurityProperties.V1Mode.ENFORCE);
            assertThat(p.getInternalMode()).isEqualTo(OmsSecurityProperties.InternalMode.ENFORCE);
            assertThat(p.getAnonymousPaths()).isEmpty();
            assertThat(p.getAuthenticatedPaths()).isEmpty();
            assertThat(p.getRolePaths()).isEmpty();
            assertThat(p.getOtherPermitPaths()).isEmpty();
            p.validate();
        }
    }
}
