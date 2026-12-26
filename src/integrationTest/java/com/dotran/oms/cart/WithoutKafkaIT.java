package com.dotran.oms.cart;

import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {"app.checkout.replies.enabled=true", "spring.kafka.bootstrap-servers=localhost:1",
        "spring.kafka.admin.operation-timeout=1s"})
@DirtiesContext // or it looks for the broker until the end of the run
@DisplayName("A broker that is down at the start")
class WithoutKafkaIT extends PostgresIT {

    @Test
    @DisplayName("the service starts all the same, and the cart works")
    void starts() {
        assertThat(customer().add(OTHERS.sell(TestItem.of("TEA"), "1000"), 2).counts()).isEqualTo("1/2/1");
    }
}
