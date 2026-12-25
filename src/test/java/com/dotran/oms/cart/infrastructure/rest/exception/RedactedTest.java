package com.dotran.oms.cart.infrastructure.rest.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Redacted")
class RedactedTest {

    private static String printed(Throwable failure) {
        StringWriter out = new StringWriter();
        Redacted.of(failure).printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    @Test
    @DisplayName("keeps every class, SQL state and stack frame of a chain, and no message")
    void chain() {
        SQLException sql = new SQLException("Failing row contains (Lan)", "23514");
        IllegalStateException failure = new IllegalStateException("Lan", new RuntimeException("Lan", sql));
        failure.addSuppressed(new RuntimeException("Lan"));

        assertThat(printed(failure)).contains("java.lang.IllegalStateException")
                .contains("Caused by: java.lang.RuntimeException").contains("Caused by: java.sql.SQLException(23514)")
                .contains("RedactedTest.chain").doesNotContain("Lan");
    }

    @Test
    @DisplayName("ends on a chain that loops")
    void loop() {
        RuntimeException first = new RuntimeException("Lan");
        first.initCause(new RuntimeException("Lan", first));

        assertThat(printed(first)).doesNotContain("Lan");
    }
}
