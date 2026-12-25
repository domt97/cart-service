package com.dotran.oms.cart.infrastructure.security;

import com.dotran.oms.cart.support.TestMetrics;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The wiring of {@link SecurityConfig}, in {@code ./gradlew test} because the integration job is not a required check:
 * a probe endpoint in each area shows which chain lets a request through. {@code jwt()} bypasses the decoder, so
 * issuer, audience and expiry are oms-core's tests.
 */
@WebMvcTest(controllers = SecuritySliceTest.Probe.class, properties = {
        "oms.security.issuer-uri=http://idp.invalid/realms/oms",
        "oms.security.jwk-set-uri=http://idp.invalid/realms/oms/certs"
})
@Import({SecurityConfig.class, SecuritySliceTest.Probe.class, TestMetrics.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("Security chains")
class SecuritySliceTest {

    @RestController
    static class Probe {
        @GetMapping({"/v1/cart/probe", "/internal/v1/cart/probe", "/probe", "/actuator/health"})
        String probe() {
            return "reached";
        }
    }

    @Autowired
    private MockMvc mvc;

    @ParameterizedTest
    @ValueSource(strings = {"/v1/cart/probe", "/internal/v1/cart/probe", "/probe", "/actuator/health"})
    @DisplayName("without a token every path is 401, actuator on the main port too")
    void noToken(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    @DisplayName("a signed-in user reaches /v1")
    void signedIn() throws Exception {
        mvc.perform(get("/v1/cart/probe").with(jwt())).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/probe", "/actuator/health"})
    @DisplayName("a path outside /v1 and /internal is denied even with a token")
    void otherPaths(String path) throws Exception {
        mvc.perform(get(path).with(jwt())).andExpect(status().isForbidden());
    }
}
