package com.dotran.oms.cart.infrastructure.config;

import com.dotran.oms.cart.infrastructure.checkout.InvalidCheckoutOutcomeException;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.FixedBackOff;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Records that fail")
class KafkaErrorHandlingConfigTest {

    @Test
    @DisplayName("the log text has class names, SQL states, the place of a parse error and our field name, nothing of the record")
    void describe() {
        OutboxPayloadDecoder decoder = new OutboxPayloadDecoder(MessagingConfig.withoutSourceInErrors(new ObjectMapper()));
        Throwable broken = catchThrowable(() -> decoder.decode("{\"sku\":\"ZQTEA\",\"reasons\":[", Object.class));
        assertThat(broken).isInstanceOf(JsonProcessingException.class);
        assertThat(KafkaErrorHandlingConfig.describe(new ListenerExecutionFailedException("ZQ", broken)))
                .startsWith("ListenerExecutionFailedException <- ").contains(" at line 1 column ").doesNotContain("ZQ");
        assertThat(KafkaErrorHandlingConfig.describe(new InvalidCheckoutOutcomeException("cartId")))
                .isEqualTo("InvalidCheckoutOutcomeException: cartId");
        assertThat(KafkaErrorHandlingConfig.describe(new UncategorizedSQLException("ZQ", "ZQ", new SQLException("ZQ", "55P03"))))
                .isEqualTo("UncategorizedSQLException <- SQLException(55P03)");
    }

    @Test
    @DisplayName("what can never work is not tried again; no database is, without limit, up to a minute apart; the rest 6 times in 35 s")
    void retries() {
        DefaultErrorHandler handler = KafkaErrorHandlingConfig.errorHandler(mock(ConsumerRecordRecoverer.class),
                KafkaErrorHandlingConfig.backOff(), new MdcPropagation(new MdcProperties()), new CartMetrics(new SimpleMeterRegistry()));
        for (Class<? extends Exception> never : List.of(JsonProcessingException.class, InvalidCheckoutOutcomeException.class,
                DataIntegrityViolationException.class)) {
            assertThat(handler.removeClassification(never)).as(never.getSimpleName()).isFalse();
        }
        assertThat(handler.removeClassification(IllegalStateException.class)).isNull();

        List<Long> waits = new ArrayList<>();
        BackOffExecution normal = KafkaErrorHandlingConfig.backOff().start();
        for (long wait = normal.nextBackOff(); wait != BackOffExecution.STOP; wait = normal.nextBackOff()) {
            waits.add(wait);
        }
        assertThat(waits).containsExactly(1000L, 2000L, 4000L, 8000L, 10000L, 10000L);
        BackOffExecution endless = KafkaErrorHandlingConfig.withoutDatabase().start();
        long last = 0;
        for (int i = 0; i < 1000; i++) {
            last = endless.nextBackOff();
        }
        assertThat(last).isEqualTo(60_000);
    }

    private final ConsumerRecordRecoverer deadLetters = mock(ConsumerRecordRecoverer.class);

    /** The same record fails three times in the real handler, whose normal back-off allows one retry. */
    private void failsThreeTimes(Exception exception) {
        // Not 0 retries: Spring Kafka then never asks which back-off a failure has.
        DefaultErrorHandler handler = KafkaErrorHandlingConfig.errorHandler(deadLetters, new FixedBackOff(0, 1),
                new MdcPropagation(new MdcProperties()), new CartMetrics(new SimpleMeterRegistry()));
        for (int i = 0; i < 3; i++) {
            try {
                handler.handleRemaining(new ListenerExecutionFailedException("x", exception),
                        List.of(new ConsumerRecord<>("CheckoutRejected", 0, 5, "key", "value")), mock(Consumer.class),
                        mock(MessageListenerContainer.class));
            } catch (KafkaException e) {
                // the record is read again
            }
        }
    }

    @Test
    @DisplayName("the handler itself: while the database server is the problem no record becomes a dead letter; a timeout or a bug does")
    void whichFailuresAreEndless() {
        failsThreeTimes(new CannotCreateTransactionException("x"));
        failsThreeTimes(new TransactionSystemException("rollback", new SQLException("closed")));
        failsThreeTimes(new UncategorizedSQLException("x", "x", new SQLException("x", "57P01")));
        failsThreeTimes(new UncategorizedSQLException("x", "x", new SQLException("x", "53100")));
        verify(deadLetters, never()).accept(any(), any());
        failsThreeTimes(new UncategorizedSQLException("x", "x", new SQLException("x", "55P03")));
        verify(deadLetters).accept(any(), any());
        failsThreeTimes(new IllegalStateException("x"));
        verify(deadLetters, times(2)).accept(any(), any());
        failsThreeTimes(new InvalidCheckoutOutcomeException("cartId"));
        verify(deadLetters, times(2 + 3)).accept(any(), any()); // each time at once
    }

    @Test
    @DisplayName("wired: our error handler, a producer that prints no record, and the dead-letter topics only with the listeners")
    void wired(CapturedOutput output) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
                .withUserConfiguration(KafkaErrorHandlingConfig.class, MessagingConfig.class)
                .withBean(ObjectMapper.class).withBean(MdcPropagation.class, () -> new MdcPropagation(new MdcProperties()))
                .withBean(CartMetrics.class, () -> new CartMetrics(new SimpleMeterRegistry()))
                // creates no topic here
                .withPropertyValues("app.kafka.dlt-replicas=3", "spring.kafka.admin.auto-create=false");
        runner.withPropertyValues("app.checkout.replies.enabled=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(DefaultErrorHandler.class).hasSingleBean(KafkaAdmin.class);
            assertThat(ReflectionTestUtils.getField(ReflectionTestUtils.getField(context.getBean(KafkaTemplate.class),
                    "producerListener"), "includeContents")).isEqualTo(false);
            assertThat(context.getBeansOfType(org.apache.kafka.clients.admin.NewTopic.class).values())
                    .extracting(topic -> topic.name() + "/" + topic.numPartitions() + "/" + topic.replicationFactor())
                    .containsExactlyInAnyOrder("CheckoutPlaced.DLT/1/3", "CheckoutRejected.DLT/1/3");
        });
        String warning = "CHECKOUT_REPLIES_ENABLED is not true";
        assertThat(output).doesNotContain(warning);
        int warnings = 0;
        for (String off : new String[]{"false", "off", ""}) {
            runner.withPropertyValues("app.checkout.replies.enabled=" + off).run(context ->
                    assertThat(context).as(off).hasNotFailed().doesNotHaveBean(org.apache.kafka.clients.admin.NewTopic.class));
            assertThat(output.getAll().split(warning, -1)).as("warned for '%s'", off).hasSize(++warnings + 1);
        }
    }
}
