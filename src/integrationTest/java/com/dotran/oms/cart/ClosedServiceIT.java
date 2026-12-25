package com.dotran.oms.cart;

import com.dotran.oms.cart.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalManagementPort;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the two real ports answer. Spring Boot applies the security chains to the management port too, so an unknown path
 * there is 401, not 404.
 */
@DisplayName("Closed by default (real servers)")
class ClosedServiceIT extends PostgresIT {

    @LocalManagementPort
    private int managementPort;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private int status(int port, String method, String path, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10)).method(method, HttpRequest.BodyPublishers.ofString("name=Lan"));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    @DisplayName("main port: every path 401 without a token, also actuator and the API docs")
    void mainPort() throws Exception {
        for (String path : new String[]{"/v1/cart/me", "/internal/v1/cart", "/actuator/health", "/actuator/metrics",
                "/api-docs", "/swagger-ui/index.html", "/nope"}) {
            assertThat(status(serverPort, "GET", path)).as(path).isEqualTo(401);
        }
        assertThat(status(serverPort, "GET", "/v1/cart/me", "Authorization", "Bearer garbage")).isEqualTo(401);
    }

    @Test
    @DisplayName("a form POST or PUT is 415 before the token is looked at, also on a percent-encoded path; a JSON one 401")
    void guard() throws Exception {
        String form = "application/x-www-form-urlencoded";
        assertThat(status(serverPort, "PUT", "/v1/cart/me", "Content-Type", form)).isEqualTo(415);
        assertThat(status(serverPort, "POST", "/v1/cart/me/lines", "Content-Type", form)).isEqualTo(415);
        assertThat(status(serverPort, "POST", "/v1/cart/me/lines", "Content-Type", "application/json")).isEqualTo(401);
        assertThat(status(serverPort, "DELETE", "/v1/cart/me/lines/x")).as("no content type needed").isEqualTo(401);
        assertThat(status(serverPort, "PUT", "/%761/cart/me", "Content-Type", form)).isEqualTo(415);
        assertThat(status(serverPort, "PUT", "/v1/cart/me", "Content-Type", "application/json")).isEqualTo(401);
    }

    @Test
    @DisplayName("a JSON PUT over 4 KB is 413, with a length and chunked; a refused answer is never cached")
    void guardSize() throws Exception {
        byte[] body = new byte[4097];
        for (HttpRequest.BodyPublisher publisher : List.of(HttpRequest.BodyPublishers.ofByteArray(body),
                HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))) { // no length: chunked
            HttpResponse<Void> response = http.send(HttpRequest.newBuilder(me()).timeout(Duration.ofSeconds(10))
                    .version(HttpClient.Version.HTTP_1_1).header("Content-Type", "application/json")
                    .PUT(publisher).build(), HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).isEqualTo(413);
            assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        }
        HttpResponse<Void> noToken = http.send(HttpRequest.newBuilder(me()).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(noToken.statusCode()).isEqualTo(401);
        assertThat(noToken.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
    }

    @Test
    @DisplayName("a real token passes the security of /v1 (404: no endpoint yet); every other path stays closed")
    void realToken() throws Exception {
        String bearer = "Bearer " + ISSUER.tokenFor(UUID.randomUUID().toString());
        assertThat(status(serverPort, "GET", "/v1/cart/me", "Authorization", bearer)).isEqualTo(404);
        // only service tokens count outside /v1: a user token has the wrong audience
        assertThat(status(serverPort, "GET", "/nope", "Authorization", bearer)).isEqualTo(401);
        assertThat(status(serverPort, "GET", "/internal/v1/cart", "Authorization", bearer)).isEqualTo(401);
    }

    private URI me() {
        return URI.create("http://localhost:" + serverPort + "/v1/cart/me");
    }

    @Test
    @DisplayName("management port: health (with the database) and metrics 200, everything else 401")
    void managementPort() throws Exception {
        assertThat(managementPort).isNotEqualTo(serverPort);
        assertThat(status(serverPort, "GET", "/v1/cart/me")).isEqualTo(401); // the first denial creates its counter
        for (String path : new String[]{"/actuator/health", "/actuator/metrics",
                "/actuator/metrics/security.jwks.fetch.failures", "/actuator/metrics/cart.security.denied"}) {
            assertThat(status(managementPort, "GET", path)).as(path).isEqualTo(200);
        }
        assertThat(status(managementPort, "GET", "/actuator/env")).isEqualTo(401);
        assertThat(status(managementPort, "GET", "/nope")).isEqualTo(401);
    }
}
