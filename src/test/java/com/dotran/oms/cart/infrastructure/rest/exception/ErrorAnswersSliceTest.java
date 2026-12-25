package com.dotran.oms.cart.infrastructure.rest.exception;

import com.dotran.oms.cart.infrastructure.config.JacksonConfig;
import com.dotran.oms.cart.infrastructure.config.JsonOnlyConfig;
import com.dotran.oms.cart.infrastructure.security.CurrentCustomer;
import com.dotran.oms.cart.infrastructure.security.SecurityConfig;
import com.dotran.oms.cart.support.TestMetrics;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The answers every endpoint shares, on a probe controller: errors, and who the customer is. */
@WebMvcTest(controllers = ErrorAnswersSliceTest.Probe.class, properties = {
        "oms.security.issuer-uri=http://idp.invalid/realms/oms",
        "oms.security.jwk-set-uri=http://idp.invalid/realms/oms/certs"
})
@Import({SecurityConfig.class, CartExceptionHandler.class, JsonOnlyConfig.class, JacksonConfig.class,
        ErrorAnswersSliceTest.Probe.class, TestMetrics.class, MdcProperties.class, RequestLoggingProperties.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Error answers")
class ErrorAnswersSliceTest {

    private static final String SECRET = "ZQSECRET";

    record Body(String sku) {
    }

    @RestController
    static class Probe {
        @GetMapping("/v1/cart/probe/{kind}")
        String fail(@PathVariable String kind) {
            throw switch (kind) {
                case "busy" -> new UncategorizedSQLException("save", "SQL", new SQLException(SECRET, "55P03"));
                case "dead" -> new TransactionSystemException("rollback", new SQLException(SECRET));
                case "fault" -> new UncategorizedSQLException("save", "SQL", new SQLException(SECRET, "23514"));
                default -> new IllegalStateException(SECRET);
            };
        }

        @PostMapping("/v1/cart/probe")
        String who(@CurrentCustomer CustomerId customer, @RequestBody Body body) {
            return "\"" + customer.getValue() + "\"";
        }
    }

    @Autowired
    private MockMvc mvc;

    private static JwtRequestPostProcessor user(String subject) {
        return jwt().jwt(t -> t.subject(subject).audience(List.of("oms-api")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"busy", "dead"})
    @DisplayName("a busy or lost database: 503 CART_BUSY + Retry-After")
    void busy(String kind, CapturedOutput output) throws Exception {
        mvc.perform(get("/v1/cart/probe/" + kind).with(jwt())).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("CART_BUSY"));
        assertThat(output).doesNotContain(SECRET);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fault", "other"})
    @DisplayName("any other failure: 500, its message neither in the answer nor in the log, also for a browser")
    void fault(String kind, CapturedOutput output) throws Exception {
        String answer = mvc.perform(get("/v1/cart/probe/" + kind).with(jwt()).header("Accept", "text/html"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.status").value(500))
                .andReturn().getResponse().getContentAsString();
        assertThat(answer).doesNotContain(SECRET);
        assertThat(output).contains("Unexpected failure").doesNotContain(SECRET);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"sku\":", "[]", "{\"sku\":12}", ""})
    @DisplayName("a body that cannot be read, or a number for a text: 400 VALIDATION_FAILED")
    void unreadable(String body) throws Exception {
        mvc.perform(post("/v1/cart/probe").with(user(UUID.randomUUID().toString()))
                        .contentType("application/json").content(body).header("Accept", "text/html"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("the customer is the token's sub; one that is not a UUID is 403 before the body is read")
    void customer() throws Exception {
        UUID lan = UUID.randomUUID();
        mvc.perform(post("/v1/cart/probe").with(user(lan.toString())).contentType("application/json")
                .content("{}")).andExpect(status().isOk()).andExpect(jsonPath("$").value(lan.toString()));
        mvc.perform(post("/v1/cart/probe").with(user("lan")).contentType("application/json")
                .content("{\"sku\":")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }
}
