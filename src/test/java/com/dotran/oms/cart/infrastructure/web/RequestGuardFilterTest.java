package com.dotran.oms.cart.infrastructure.web;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("RequestGuardFilter")
class RequestGuardFilterTest {

    private static final String PATH = "/v1/cart/me/lines";
    private static final String CHECKOUT = "/v1/cart/me/checkout";

    private final RequestGuardFilter filter = new RequestGuardFilter();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain = new MockFilterChain();

    private static MockHttpServletRequest request(String method, String servletPath, String type, int bytes) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, servletPath);
        request.setServletPath(servletPath);
        request.setContentType(type);
        request.setContent(new byte[bytes]);
        return request;
    }

    /** As Tomcat gives a chunked body: no length. */
    private static MockHttpServletRequest chunked(int bytes) {
        return chunked(PATH, bytes);
    }

    private static MockHttpServletRequest chunked(String path, int bytes) {
        byte[] body = new byte[bytes];
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", path) {
            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }
        };
        request.setServletPath(path);
        request.setContentType("application/json");
        request.setContent(body);
        return request;
    }

    private void refused(MockHttpServletRequest request, int status, String code) throws Exception {
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentAsString()).contains("\"code\":\"" + code + "\"");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(chain.getRequest()).as("nothing behind the guard runs").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT"})
    @DisplayName("POST and PUT are guarded alike: 415 and 413")
    void bothMethods(String method) throws Exception {
        refused(request(method, PATH, "text/plain", 10), 415, "UNSUPPORTED_MEDIA_TYPE");
        MockHttpServletResponse large = new MockHttpServletResponse();
        filter.doFilter(request(method, PATH, "application/json", 4097), large, chain);
        assertThat(large.getStatus()).isEqualTo(413);
        assertThat(chain.getRequest()).isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"application/x-www-form-urlencoded", "multipart/form-data; boundary=x", "text/plain", "*/*",
            "application/*", "nonsense"})
    @DisplayName("a PUT that is not JSON → 415")
    void notJson(String type) throws Exception {
        refused(request("PUT", PATH, type, 10), 415, "UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    @DisplayName("a body over 4 KB → 413")
    void size() throws Exception {
        refused(request("PUT", PATH, "application/json", 4097), 413, "PAYLOAD_TOO_LARGE");
    }

    @Test
    @DisplayName("a chunked body over 4 KB → 413")
    void chunkedTooLarge() throws Exception {
        refused(chunked(4097), 413, "PAYLOAD_TOO_LARGE");
    }

    @Test
    @DisplayName("4 KB passes; a chunked one keeps its body")
    void largestAllowed() throws Exception {
        filter.doFilter(request("PUT", PATH, "application/json;charset=UTF-8", 4096), response, chain);
        assertThat(chain.getRequest()).isNotNull();

        MockFilterChain second = new MockFilterChain();
        filter.doFilter(chunked(4096), new MockHttpServletResponse(), second);
        assertThat(((HttpServletRequest) second.getRequest()).getInputStream().readAllBytes()).hasSize(4096);
    }

    @Test
    @DisplayName("the checkout takes 16 KB, also with an encoded path and a chunked body; nothing next to it does")
    void checkout() throws Exception {
        MockHttpServletRequest encoded = request("POST", CHECKOUT, "application/json", 16384);
        encoded.setRequestURI("/v1/cart/me/%63heckout");
        for (MockHttpServletRequest allowed : new MockHttpServletRequest[]{encoded, chunked(CHECKOUT, 16384)}) {
            MockFilterChain passed = new MockFilterChain();
            filter.doFilter(allowed, new MockHttpServletResponse(), passed);
            assertThat(((HttpServletRequest) passed.getRequest()).getInputStream().readAllBytes()).hasSize(16384);
        }
        for (MockHttpServletRequest tooLarge : new MockHttpServletRequest[]{request("POST", CHECKOUT, "application/json", 16385),
                chunked(CHECKOUT, 16385), request("POST", CHECKOUT + "/x", "application/json", 4097), chunked("/v1/cart/me/checkouts", 4097)}) {
            MockHttpServletResponse answer = new MockHttpServletResponse();
            filter.doFilter(tooLarge, answer, chain);
            assertThat(answer.getStatus()).isEqualTo(413);
            assertThat(chain.getRequest()).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "DELETE"})
    @DisplayName("GET and DELETE pass without a content type, never cached")
    void noBody(String method) throws Exception {
        filter.doFilter(request(method, PATH, null, 0), response, chain);
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    @DisplayName("the decoded path decides, not the raw one; other paths are not guarded")
    void decodedPath() throws Exception {
        MockHttpServletRequest encoded = request("PUT", PATH, "text/plain", 1);
        encoded.setRequestURI("/%761/cart/me/lines");
        refused(encoded, 415, "UNSUPPORTED_MEDIA_TYPE");

        MockFilterChain other = new MockFilterChain();
        filter.doFilter(request("PUT", "/other", "text/plain", 1), new MockHttpServletResponse(), other);
        assertThat(other.getRequest()).isNotNull();
    }
}
