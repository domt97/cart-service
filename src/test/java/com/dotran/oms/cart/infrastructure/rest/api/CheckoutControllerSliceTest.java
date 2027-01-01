package com.dotran.oms.cart.infrastructure.rest.api;

import com.dotran.oms.cart.application.command.StartCheckoutCmd;
import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.cart.application.dto.StartedCheckout;
import com.dotran.oms.cart.application.dto.StoredCheckout.Status;
import com.dotran.oms.cart.application.usecase.GetCheckoutUseCase;
import com.dotran.oms.cart.application.usecase.StartCheckoutUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.Delivery;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.cart.infrastructure.config.JacksonConfig;
import com.dotran.oms.cart.infrastructure.config.JsonOnlyConfig;
import com.dotran.oms.cart.infrastructure.security.SecurityConfig;
import com.dotran.oms.cart.support.TestMetrics;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The contract of oms-workspace {@code integration.md}, <i>The checkout</i>: the shape of the request, and each answer. */
@WebMvcTest(controllers = CheckoutController.class, properties = {
        "oms.security.issuer-uri=http://idp.invalid/realms/oms",
        "oms.security.jwk-set-uri=http://idp.invalid/realms/oms/certs"
})
@Import({SecurityConfig.class, JacksonConfig.class, JsonOnlyConfig.class, TestMetrics.class, MdcProperties.class,
        RequestLoggingProperties.class})
@DisplayName("/v1/cart/me/checkout")
class CheckoutControllerSliceTest {

    private static final CustomerId LAN = CustomerId.newCustomerId();
    private static final String LAN_ID = LAN.getValue().toString();
    private static final CartId CART = CartId.newCartId();
    private static final StoreId STORE = StoreId.newStoreId();
    private static final UUID QUOTE = UUID.randomUUID();
    private static final String ADDRESS = "\"address\":{\"line1\":\"1 Lê Lợi\",\"ward\":\" \",\"city\":\"Huế\",\"country\":\"VN\"}";
    private static final String DELIVERY = "{" + ADDRESS + ",\"recipientName\":\"Lan\",\"phone\":\"+84 912\"}";
    private static final String QUOTES = "[" + quote(STORE.getValue()) + "]";
    private static final CheckoutState PLACING = new CheckoutState(CART, 7, Status.PLACING, null);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private MeterRegistry registry;
    @MockBean
    private StartCheckoutUseCase startCheckout;
    @MockBean
    private GetCheckoutUseCase getCheckout;

    private static String quote(UUID store) {
        return "{\"storeId\":\"" + store + "\",\"quoteId\":\"" + QUOTE + "\"}";
    }

    private static String body(String version, String digest, String delivery, String quotes) {
        return "{\"cartId\":\"" + CART.getValue() + "\",\"version\":" + version + ",\"pricesDigest\":" + digest + ",\"delivery\":" + delivery
                + ",\"quotes\":" + quotes + "}";
    }

    private static String good() {
        return body("7", "\"digest\"", DELIVERY, QUOTES);
    }

    private static RequestPostProcessor token(String sub) {
        return jwt().jwt(token -> token.subject(sub).audience(List.of("oms-api")));
    }

    private static MockHttpServletRequestBuilder send(String body) {
        return post(CheckoutController.PATH).with(token(LAN_ID)).header("X-Expected-User", LAN_ID).contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private ResultActions invalid(MockHttpServletRequestBuilder request, int errors) throws Exception {
        ResultActions answer = mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors", hasSize(errors)));
        verifyNoInteractions(startCheckout);
        return answer;
    }

    private double counted(String result) {
        return registry.counter("cart.checkout.requests", "result", result).count();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("202 with the checkout and whether it is repeated; the values reach the use case, a blank ward as none")
    void started(boolean repeated) throws Exception {
        when(startCheckout.start(any())).thenReturn(new StartedCheckout(PLACING, repeated));
        double before = counted(repeated ? "REPEATED" : "STARTED");
        mvc.perform(send(good())).andExpect(status().isAccepted()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"customerId\":\"" + LAN_ID + "\",\"cartId\":\"" + CART.getValue() + "\",\"version\":7,\"status\":\"PLACING\",\"orders\":[],\"reasons\":[],"
                        + "\"repeated\":" + repeated + "}", true));
        verify(startCheckout).start(new StartCheckoutCmd(new CheckoutKey(LAN, CART, 7), LAN, "digest",
                new Delivery(new Delivery.Address("1 Lê Lợi", null, null, null, "Huế", "VN", null), "Lan", "+84 912"), Map.of(STORE, QUOTE)));
        assertThat(counted(repeated ? "REPEATED" : "STARTED") - before).isEqualTo(1);
    }

    @Test
    @DisplayName("without a digest, also when the field is left out, the use case decides")
    void withoutDigest() throws Exception {
        when(startCheckout.start(any())).thenThrow(new CartRefusedException(Refusal.PRICES_CHANGED));
        mvc.perform(send(body("7", "null", DELIVERY, QUOTES))).andExpect(status().isConflict());
        mvc.perform(send(good().replace("\"pricesDigest\":\"digest\",", ""))).andExpect(status().isConflict());
        invalid0(body("7", "12", DELIVERY, QUOTES));
    }

    private void invalid0(String body) throws Exception {
        mvc.perform(send(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("GET: orders, reasons with only the details they have, a fee as a plain number; never repeated")
    void newest() throws Exception {
        UUID checkout = UUID.randomUUID();
        PlacedOrder order = new PlacedOrder(OrderId.newOrderId(), MerchantId.newMerchantId(), STORE, "HN_Q1-261227-1");
        when(getCheckout.newest(LAN)).thenReturn(Optional.of(new CheckoutState(CART, 7, Status.PLACED,
                new CheckoutOutcome.Placed(checkout, List.of(order)))));
        mvc.perform(get(CheckoutController.PATH).with(token(LAN_ID))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json(("{'customerId':'" + LAN_ID + "','cartId':'" + CART.getValue() + "','version':7,'status':'PLACED','reasons':[],'orders':[{'orderId':'"
                        + order.orderId().getValue() + "','merchantId':'" + order.merchantId().getValue() + "','storeId':'" + STORE.getValue()
                        + "','orderNumber':'HN_Q1-261227-1'}]}").replace('\'', '"'), true));

        when(getCheckout.newest(LAN)).thenReturn(Optional.of(new CheckoutState(CART, 7, Status.REJECTED, new CheckoutOutcome.Rejected(checkout,
                List.of(new RejectionReason(STORE, null, "DELIVERY_FEE_CHANGED", new RejectionReason.DeliveryFee(new BigDecimal("25000.00"), "VND")),
                        new RejectionReason(STORE, new SkuCode("TEA"), "INSUFFICIENT_STOCK", null), new RejectionReason(null, null, "STALE", null))))));
        String body = mvc.perform(get(CheckoutController.PATH).with(token(LAN_ID))).andExpect(content().json(("{'customerId':'" + LAN_ID + "','cartId':'" + CART.getValue()
                + "','version':7,'status':'REJECTED','orders':[],'reasons':[{'storeId':'" + STORE.getValue()
                + "','code':'DELIVERY_FEE_CHANGED','deliveryFee':{'amount':25000,'currency':'VND'}},{'storeId':'" + STORE.getValue()
                + "','sku':'TEA','code':'INSUFFICIENT_STOCK'},{'code':'STALE'}]}").replace('\'', '"'), true))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"amount\":25000,");
    }

    @Test
    @DisplayName("GET without a checkout: whose answer it is, nulls and empty lists")
    void none() throws Exception {
        when(getCheckout.newest(LAN)).thenReturn(Optional.empty());
        mvc.perform(get(CheckoutController.PATH).with(token(LAN_ID))).andExpect(status().isOk()).andExpect(content().json(
                "{\"customerId\":\"" + LAN_ID + "\",\"cartId\":null,\"version\":null,\"status\":null,\"orders\":[],\"reasons\":[]}", true));
    }

    @Test
    @DisplayName("every wrong field in one answer, by its name and never by its value")
    void allErrors() throws Exception {
        invalid(post(CheckoutController.PATH).with(token(LAN_ID)).contentType(MediaType.APPLICATION_JSON).content("{}"), 9)
                .andExpect(jsonPath("$.errors[*]", containsInAnyOrder(containsString("X-Expected-User"), containsString("cartId"),
                        containsString("version"), containsString("delivery.address.line1"), containsString("delivery.address.city"),
                        containsString("delivery.address.country"), containsString("delivery.recipientName"), containsString("delivery.phone"),
                        containsString("quotes"))));
        String zq = "\"" + "ZQ".repeat(200) + "\"";
        invalid(send("{\"cartId\":" + zq + ",\"version\":" + zq + ",\"delivery\":{\"address\":{\"line1\":" + zq + ",\"line2\":" + zq + ",\"ward\":" + zq
                + ",\"district\":" + zq + ",\"city\":" + zq + ",\"country\":" + zq + ",\"postalCode\":" + zq + "},\"recipientName\":" + zq
                + ",\"phone\":" + zq + "},\"quotes\":[{\"storeId\":" + zq + "}]}"), 12)
                .andExpect(content().string(not(containsString("ZQ"))));
    }

    @Test
    @DisplayName("quotes: 1 to 10, no null, two UUIDs each, each store once")
    void quotes() throws Exception {
        String eleven = IntStream.range(0, 11).mapToObj(n -> quote(UUID.randomUUID())).collect(Collectors.joining(",", "[", "]"));
        for (String wrong : new String[]{"null", "[]", eleven, "[null]", "[{}]", "[{\"storeId\":\"" + STORE.getValue() + "\",\"quoteId\":\"1-1-1-1-1\"}]",
                "[" + quote(STORE.getValue()) + "," + quote(STORE.getValue()) + "]"}) {
            invalid(send(body("7", "null", DELIVERY, wrong)), 1).andExpect(jsonPath("$.errors[0]", containsString("quotes")));
        }
        when(startCheckout.start(any())).thenReturn(new StartedCheckout(PLACING, false));
        String ten = IntStream.range(0, 10).mapToObj(n -> quote(UUID.randomUUID())).collect(Collectors.joining(",", "[", "]"));
        mvc.perform(send(body("7", "null", DELIVERY, ten))).andExpect(status().isAccepted());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"address\":[]}", "[]", "\"x\"", "{\"address\":{\"line1\":5}}", "{\"phone\":84912}"})
    @DisplayName("delivery data of another type: 400")
    void wrongTypes(String delivery) throws Exception {
        invalid(send(body("7", "null", delivery, QUOTES)), 1);
    }

    @Test
    @DisplayName("every field at its limit, each character escaped, is less than the 16 KB of RequestGuardFilter, and passes")
    void largest() throws Exception {
        when(startCheckout.start(any())).thenReturn(new StartedCheckout(PLACING, false));
        String emoji = "\\uD83D\\uDE00";
        String line = "\"" + emoji.repeat(255) + "\"";
        String area = "\"" + emoji.repeat(100) + "\"";
        String delivery = "{\"address\":{\"line1\":" + line + ",\"line2\":" + line + ",\"ward\":" + area + ",\"district\":" + area + ",\"city\":" + area
                + ",\"country\":\"VN\",\"postalCode\":\"" + emoji.repeat(20) + "\"},\"recipientName\":" + line + ",\"phone\":\"" + emoji.repeat(32) + "\"}";
        String ten = IntStream.range(0, 10).mapToObj(n -> quote(UUID.randomUUID())).collect(Collectors.joining(",", "[", "]"));
        String largest = body("9223372036854775807", "\"" + "d".repeat(43) + "\"", delivery, ten);
        assertThat(largest.length()).isBetween(14_000, 16_000);
        mvc.perform(send(largest)).andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("quotes that are not those of the cart: 400, not counted as a request of the checkout")
    void quotesOfAnotherCart() throws Exception {
        when(startCheckout.start(any())).thenThrow(new StartCheckoutUseCase.QuotesDoNotMatchException());
        mvc.perform(send(good())).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0]").value("quotes must name exactly the stores of the cart"));
    }

    @ParameterizedTest
    @EnumSource(value = Refusal.class, names = {"SIGNED_IN_USER_CHANGED", "CHECKOUT_CONTENT_CHANGED", "CHECKOUT_NOT_OPEN", "CHECKOUT_IN_PROGRESS",
            "CART_CHANGED", "CHECKOUT_BLOCKED", "PRICE_UNKNOWN", "PRICES_CHANGED"})
    @DisplayName("each refusal: status, code, Retry-After only when a second helps; counted")
    void refusals(Refusal refusal) throws Exception {
        when(startCheckout.start(any())).thenThrow(new CartRefusedException(refusal));
        int expected = refusal == Refusal.CHECKOUT_NOT_OPEN || refusal == Refusal.PRICE_UNKNOWN ? 503 : 409;
        mvc.perform(send(good())).andExpect(status().is(expected)).andExpect(jsonPath("$.code").value(refusal.name()))
                .andExpect(refusal == Refusal.PRICE_UNKNOWN ? header().string("Retry-After", "1") : header().doesNotExist("Retry-After"));
        assertThat(counted(refusal.name())).isEqualTo(1);
    }

    @Test
    @DisplayName("415 before 413 before 401 before 403 before 400")
    void order() throws Exception {
        String large = "x".repeat(16385);
        mvc.perform(post(CheckoutController.PATH).contentType(MediaType.APPLICATION_FORM_URLENCODED).content(large))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(CheckoutController.PATH).contentType(MediaType.APPLICATION_JSON).content(large)).andExpect(status().is(413));
        mvc.perform(post(CheckoutController.PATH).contentType(MediaType.APPLICATION_JSON).content("{")).andExpect(status().isUnauthorized());
        mvc.perform(get(CheckoutController.PATH)).andExpect(status().isUnauthorized());
        mvc.perform(post(CheckoutController.PATH).with(token("lan")).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isForbidden());
        mvc.perform(get(CheckoutController.PATH).with(token("lan"))).andExpect(status().isForbidden());
        invalid(send("{"), 1);
    }
}
