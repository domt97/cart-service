package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.OtherServices;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "logging.level.root=TRACE")
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Logs at TRACE")
class LogSecrecyIT extends PostgresIT {

    @Test
    @DisplayName("no SKU, product, photo, note, store name, key, token or secret, in good and in bad calls")
    void nothingOfTheCart(CapturedOutput output) {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("ZQSKU"), "987654");
        UUID key = UUID.randomUUID();
        String line = lan.add(tea, 2, key).get("line.lineId");
        lan.add(tea, 3, key);
        lan.set(line, 5);
        assertThat(lan.set(line, 5, "\"ZQNOTE\"").status()).isEqualTo(200);
        assertThat(lan.set(line, 5, "\"ZQ" + "x".repeat(99) + "\"").status()).isEqualTo(400);
        assertThat(lan.page().body()).contains("ZQPRODUCT", "987654", "ZQNOTE");
        lan.add(TestItem.of("ZQGONE"), 1);
        lan.add(new TestItem(tea.merchantId(), tea.storeId(), tea.productId(), "ZQ\\u0000"), 1);
        lan.add(new TestItem(tea.merchantId(), tea.storeId(), tea.productId(), "ZQ\"BROKEN"), 1);
        OTHERS.storesDown(true);
        OTHERS.inventoryDown(true);
        lan.page();
        lan.add(tea, 1);
        jdbc.execute("ALTER TABLE cart_lines ADD CONSTRAINT ck_test CHECK (quantity <> 77)");
        try {
            assertThat(lan.set(line, 77).status()).isEqualTo(500);
        } finally {
            jdbc.execute("ALTER TABLE cart_lines DROP CONSTRAINT ck_test");
        }

        assertThat(output).as("the capture works").contains("POST /v1/cart/me/lines").contains("GET /v1/cart/me ").contains("23514").contains("TRACE");
        for (String secret : new String[]{"ZQ", "987654", key.toString(), lan.token, OtherServices.SERVICE_TOKEN}) {
            assertThat(output.getAll().contains(secret)).as("%.12s in the log", secret).isFalse();
        }
    }
}
