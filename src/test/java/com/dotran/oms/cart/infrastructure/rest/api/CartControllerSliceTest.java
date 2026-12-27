package com.dotran.oms.cart.infrastructure.rest.api;

import com.dotran.oms.cart.application.command.AddLineCmd;
import com.dotran.oms.cart.application.command.ClearCartCmd;
import com.dotran.oms.cart.application.command.RemoveLineCmd;
import com.dotran.oms.cart.application.command.SetQuantityCmd;
import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.CartView;
import com.dotran.oms.cart.application.dto.ChangedLine;
import com.dotran.oms.cart.application.dto.ClosedCart;
import com.dotran.oms.cart.application.usecase.AddLineUseCase;
import com.dotran.oms.cart.application.usecase.ClearCartUseCase;
import com.dotran.oms.cart.application.usecase.GetCartSummaryUseCase;
import com.dotran.oms.cart.application.usecase.GetCartUseCase;
import com.dotran.oms.cart.application.usecase.RemoveLineUseCase;
import com.dotran.oms.cart.application.usecase.SetQuantityUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.domain.model.CartFacts;
import com.dotran.oms.cart.domain.model.CartLine;
import com.dotran.oms.cart.domain.model.CartPage;
import com.dotran.oms.cart.domain.model.CartStatus;
import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.Note;
import com.dotran.oms.cart.domain.model.NoteChange;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.cart.domain.model.StockFacts;
import com.dotran.oms.cart.domain.model.StoreFacts;
import com.dotran.oms.cart.infrastructure.config.JacksonConfig;
import com.dotran.oms.cart.infrastructure.config.JsonOnlyConfig;
import com.dotran.oms.cart.infrastructure.security.SecurityConfig;
import com.dotran.oms.cart.support.TestMetrics;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.dotran.oms.cart.support.TestItems.item;
import static com.dotran.oms.cart.support.TestItems.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The contract of oms-workspace {@code integration.md}: each answer, its code, and their order. */
@WebMvcTest(controllers = CartController.class, properties = {
        "oms.security.issuer-uri=http://idp.invalid/realms/oms",
        "oms.security.jwk-set-uri=http://idp.invalid/realms/oms/certs"
})
@Import({SecurityConfig.class, JacksonConfig.class, JsonOnlyConfig.class, TestMetrics.class, MdcProperties.class,
        RequestLoggingProperties.class})
@DisplayName("/v1/cart/me")
class CartControllerSliceTest {

    private static final String ME = "/v1/cart/me";
    private static final CustomerId LAN = CustomerId.newCustomerId();
    private static final String LAN_ID = LAN.getValue().toString();
    private static final Item TEA = item(StoreId.newStoreId(), "TEA");
    private static final UUID KEY = UUID.randomUUID();
    private static final CartId CART = CartId.newCartId();
    private static final CartSummary SUMMARY = new CartSummary(LAN, CART, 7L, 101, 2);
    private static final CartLine LINE = new CartLine(UUID.randomUUID(), TEA, new Quantity(99), priced("1"), null);
    private static final String SHORT_FORM = "\"customerId\":\"" + LAN_ID + "\",\"cartId\":\"" + CART.getValue()
            + "\",\"version\":7,\"itemCount\":101,\"lineCount\":2";
    private static final String WITH_LINE = "{" + SHORT_FORM + ",\"line\":{\"lineId\":\"" + LINE.id()
            + "\",\"quantity\":99,\"atMaximum\":true}}";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private MeterRegistry registry;
    @MockBean
    private GetCartUseCase getCart;
    @MockBean
    private GetCartSummaryUseCase getSummary;
    @MockBean
    private AddLineUseCase addLine;
    @MockBean
    private SetQuantityUseCase setQuantity;
    @MockBean
    private RemoveLineUseCase removeLine;
    @MockBean
    private ClearCartUseCase clearCart;

    private static RequestPostProcessor token(String sub) {
        return jwt().jwt(token -> token.subject(sub).audience(List.of("oms-api")));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request) {
        return request.with(token(LAN_ID)).header("X-Expected-User", LAN_ID);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return as(request).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String addBody(String quantity) {
        return "{\"merchantId\":\"" + TEA.merchantId().getValue() + "\",\"storeId\":\"" + TEA.storeId().getValue()
                + "\",\"productId\":\"" + TEA.productId().getValue() + "\",\"sku\":\"TEA\",\"quantity\":" + quantity + "}";
    }

    private static MockHttpServletRequestBuilder add(String body) {
        return json(post(ME + "/lines"), body).header("Idempotency-Key", KEY.toString());
    }

    private void invalid(MockHttpServletRequestBuilder request, int errors) throws Exception {
        mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors", hasSize(errors)));
        verifyNoInteractions(addLine, setQuantity, removeLine, clearCart);
    }

    @Test
    @DisplayName("the page: every field of the contract, amounts as plain numbers, flags as codes")
    void page() throws Exception {
        CartLine line = new CartLine(LINE.id(), TEA, new Quantity(2), priced("120000.50"), new Note("no sugar"));
        CartFacts facts = new CartFacts(Map.of(TEA.storeId(), new StoreFacts(true, "Shop now", "ACTIVE", "VND", false, List.of(),
                Map.of("TEA", new StoreFacts.SkuFacts(true, TEA.productId().getValue(), "Tea", null, null, new BigDecimal("1E+5"),
                        "VND", "ACTIVE", "ACTIVE")))),
                Map.of(TEA.storeId(), Map.of("TEA", new StockFacts(true, TEA.productId().getValue(), true, 1))));
        when(getCart.get(LAN)).thenReturn(new CartView(SUMMARY, CartStatus.CHECKING_OUT, CartPage.of(List.of(line), facts), "digest", null));
        String body = mvc.perform(get(ME).with(token(LAN_ID))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json(("{" + SHORT_FORM + """
                        ,"status":"CHECKING_OUT","total":200000,"currency":"VND","checkoutBlocked":true,"pricesDigest":"digest","closedCart":null,"stores":[{"merchantId":"%s",
                        "storeId":"%s","storeName":"Shop now","flags":["STORE_CLOSED"],"blocked":true,"currency":"VND",
                        "subtotal":200000,"lines":[{"lineId":"%s","productId":"%s","sku":"TEA","productName":"Tea","skuName":null,
                        "thumbnailUrl":null,"quantity":2,"note":"no sugar","price":100000,"currency":"VND","lineTotal":200000,
                        "priceWhenAdded":120000.5,"availableQuantity":1,"flags":["INSUFFICIENT_STOCK","PRICE_CHANGED"],
                        "blocked":true}]}]}""").formatted(TEA.merchantId().getValue(), TEA.storeId().getValue(), LINE.id(),
                        TEA.productId().getValue()), true)).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"price\":100000,").contains("\"total\":200000,");
    }

    @Test
    @DisplayName("no cart, closed after 7 days")
    void closedCart() throws Exception {
        when(getCart.get(LAN)).thenReturn(new CartView(CartSummary.none(LAN), null, CartPage.of(List.of(), CartFacts.UNKNOWN), null,
                new ClosedCart(CART, Instant.parse("2026-12-25T09:00:00Z"), 3)));
        mvc.perform(get(ME).with(token(LAN_ID))).andExpect(status().isOk()).andExpect(content().json("""
                {"customerId":"%s","cartId":null,"status":null,"version":null,"itemCount":0,"lineCount":0,"stores":[],"total":null,"currency":null,
                 "checkoutBlocked":false,"pricesDigest":null,"closedCart":{"cartId":"%s","closedAt":"2026-12-25T09:00:00Z","itemCount":3}}
                """.formatted(LAN_ID, CART.getValue()), true));
    }

    @Test
    @DisplayName("summary: the short form, never cached; without a cart nulls and zeros")
    void summary() throws Exception {
        when(getSummary.get(LAN)).thenReturn(SUMMARY);
        mvc.perform(get(ME + "/summary").with(token(LAN_ID))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{" + SHORT_FORM + "}", true));
        when(getSummary.get(LAN)).thenReturn(CartSummary.none(LAN));
        mvc.perform(get(ME + "/summary").with(token(LAN_ID))).andExpect(content().json("{\"customerId\":\"" + LAN_ID
                + "\",\"cartId\":null,\"version\":null,\"itemCount\":0,\"lineCount\":0}", true));
    }

    @Test
    @DisplayName("add: the short form and the line; the values reach the use case")
    void added() throws Exception {
        when(addLine.add(any())).thenReturn(new ChangedLine(SUMMARY, LINE));
        mvc.perform(add(addBody("3"))).andExpect(status().isOk()).andExpect(content().json(WITH_LINE, true));
        verify(addLine).add(new AddLineCmd(LAN, LAN, KEY, TEA, new Quantity(3)));
        assertThat(registry.counter("cart.add", "result", "ADDED").count()).isPositive();

        when(addLine.add(any())).thenReturn(new ChangedLine(SUMMARY, null));
        mvc.perform(add(addBody("3"))).andExpect(content().json("{" + SHORT_FORM + ",\"line\":null}", true));
    }

    @Test
    @DisplayName("set, remove (no content type needed) and clear")
    void others() throws Exception {
        String line = ME + "/lines/" + LINE.id();
        when(setQuantity.set(new SetQuantityCmd(LAN, LAN, LINE.id(), new Quantity(99), NoteChange.KEEP))).thenReturn(new ChangedLine(SUMMARY, LINE));
        mvc.perform(json(put(line), "{\"quantity\":99}")).andExpect(content().json(WITH_LINE, true));
        when(removeLine.remove(new RemoveLineCmd(LAN, LAN, LINE.id()))).thenReturn(SUMMARY);
        mvc.perform(as(delete(line))).andExpect(status().isOk()).andExpect(content().json("{" + SHORT_FORM + "}", true));
        when(clearCart.clear(new ClearCartCmd(LAN, LAN, CART, 5_000_000_000L))).thenReturn(CartSummary.none(LAN));
        mvc.perform(json(post(ME + "/clear"), "{\"cartId\":\"" + CART.getValue() + "\",\"version\":5000000000}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.itemCount").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "100", "-1", "1.5", "2.0", "\"2\"", "true", "null", "4294967297", "[1]", "1e400"})
    @DisplayName("a quantity that is not a whole number from 1 to 99: 400")
    void wrongQuantity(String quantity) throws Exception {
        invalid(add(addBody(quantity)), 1);
        invalid(json(put(ME + "/lines/" + LINE.id()), "{\"quantity\":" + quantity + "}"), 1);
    }

    @Test
    @DisplayName("a note: absent keeps it, null and blank remove it, also 101 blanks; else the text as typed")
    void note() throws Exception {
        when(setQuantity.set(any())).thenReturn(new ChangedLine(SUMMARY, LINE));
        String emoji = "\uD83C\uDF75".repeat(100);
        Map<String, NoteChange> bodies = Map.of("", NoteChange.KEEP, ",\"note\":null", NoteChange.to(null),
                ",\"note\":\"\"", NoteChange.to(null), ",\"note\":\"" + " ".repeat(101) + "\"", NoteChange.to(null),
                ",\"note\":\" no sugar \"", NoteChange.to(new Note(" no sugar ")),
                ",\"note\":\"" + emoji + "\"", NoteChange.to(new Note(emoji)));
        for (Map.Entry<String, NoteChange> each : bodies.entrySet()) {
            clearInvocations(setQuantity);
            mvc.perform(json(put(ME + "/lines/" + LINE.id()), "{\"quantity\":2" + each.getKey() + "}")).andExpect(status().isOk());
            verify(setQuantity).set(new SetQuantityCmd(LAN, LAN, LINE.id(), new Quantity(2), each.getValue()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "true", "[]", "{}", "\"A\\u0000\"", "\"\\ud83c\""})
    @DisplayName("a note that is not a text, or cannot be saved: 400")
    void wrongNote(String note) throws Exception {
        invalid(json(put(ME + "/lines/" + LINE.id()), "{\"quantity\":1,\"note\":" + note + "}"), 1);
    }

    @Test
    @DisplayName("a note of 101 characters: 400, together with the other wrong fields")
    void longNote() throws Exception {
        invalid(json(put(ME + "/lines/" + LINE.id()), "{\"quantity\":0,\"note\":\"" + "x".repeat(101) + "\"}"), 2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "1.0", "\"1\"", "null", "9223372036854775808"})
    @DisplayName("a version that is not one: 400")
    void wrongVersion(String version) throws Exception {
        invalid(json(post(ME + "/clear"), "{\"cartId\":\"" + CART.getValue() + "\",\"version\":" + version + "}"), 1);
    }

    @Test
    @DisplayName("every wrong value in one answer; short UUIDs are none")
    void allErrors() throws Exception {
        invalid(post(ME + "/lines").with(token(LAN_ID)).contentType(MediaType.APPLICATION_JSON).content("{}"), 7);
        invalid(post(ME + "/lines").with(token(LAN_ID)).contentType(MediaType.APPLICATION_JSON).header("X-Expected-User", "x")
                .header("Idempotency-Key", "1-1-1-1-1").content("{\"merchantId\":\"1-1-1-1-1\",\"storeId\":\"\","
                        + "\"productId\":null,\"sku\":\" \",\"quantity\":0}"), 7);
        invalid(put(ME + "/lines/x").with(token(LAN_ID)).contentType(MediaType.APPLICATION_JSON).content("{}"), 3);
        invalid(delete(ME + "/lines/x").with(token(LAN_ID)), 2);
        invalid(post(ME + "/clear").with(token(LAN_ID)).contentType(MediaType.APPLICATION_JSON).content("{}"), 3);
    }

    @Test
    @DisplayName("415 before 401 before 403 before 400")
    void order() throws Exception {
        mvc.perform(post(ME + "/lines").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("a=b"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(ME + "/lines").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ME + "/lines").with(token("lan")).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isForbidden());
        invalid(json(post(ME + "/lines"), "{"), 1);
    }

    @ParameterizedTest
    @EnumSource(Refusal.class)
    @DisplayName("each refusal has its status and code; a 503 says when to try again, but not while checkouts are off")
    void refusals(Refusal refusal) throws Exception {
        when(addLine.add(any())).thenThrow(new CartRefusedException(refusal));
        int expected = switch (refusal) {
            case ITEM_NOT_FOUND, LINE_NOT_FOUND -> 404;
            case STORE_UNAVAILABLE, CART_BUSY, PRICE_UNKNOWN, CHECKOUT_NOT_OPEN -> 503;
            default -> 409;
        };
        mvc.perform(add(addBody("1")).header("Accept", "text/html")).andExpect(status().is(expected))
                .andExpect(jsonPath("$.code").value(refusal.name()))
                .andExpect(expected == 503 && refusal != Refusal.CHECKOUT_NOT_OPEN ? header().string("Retry-After", "1") : header().doesNotExist("Retry-After"));
        assertThat(registry.counter("cart.add", "result", refusal.name()).count()).isEqualTo(1);
    }
}
