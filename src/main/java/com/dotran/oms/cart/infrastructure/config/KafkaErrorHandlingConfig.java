package com.dotran.oms.cart.infrastructure.config;

import com.dotran.oms.cart.infrastructure.checkout.InvalidCheckoutOutcomeException;
import com.dotran.oms.cart.infrastructure.logging.Redacted;
import com.dotran.oms.cart.infrastructure.message.KafkaMdc;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.persistence.DatabaseFailures;
import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * What happens to a record that fails (after order-service's). One that can never work goes to {@code <topic>.DLT} at once. While the
 * database server is the problem it is tried again without limit, as nothing is wrong with the record. Anything else, a lock or statement timeout too:
 * 6 more times in 35 s, then the DLT.
 * <p>
 * No line quotes the record or an exception's message (what a customer buys is in no log): class names, SQL states, the place of a parse
 * error, and the field that {@link InvalidCheckoutOutcomeException} names. Spring Kafka would log each retry itself, with the messages: it
 * gets DEBUG here, its loggers are pinned at INFO (application.yaml), and the line of a failed attempt is ours.
 */
@Slf4j
@Configuration
public class KafkaErrorHandlingConfig {

    static final String DLT_SUFFIX = ".DLT";
    static final int MAX_RETRIES = 6;
    static final long LONGEST_WAIT_WITHOUT_DATABASE_MS = 60_000L;

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaOperations<?, ?> kafka, MdcPropagation mdcPropagation, CartMetrics metrics) {
        // Partition -1: Kafka picks one, the DLT has fewer than the topic.
        return errorHandler(new DeadLetterPublishingRecoverer(kafka,
                (record, exception) -> new TopicPartition(record.topic() + DLT_SUFFIX, -1)), backOff(), mdcPropagation, metrics);
    }

    /** Boot's own one prints the start of a record that could not be sent; the only records sent here are dead letters. */
    @Bean
    ProducerListener<Object, Object> kafkaProducerListener() {
        LoggingProducerListener<Object, Object> listener = new LoggingProducerListener<>();
        listener.setIncludeContents(false);
        return listener;
    }

    static DefaultErrorHandler errorHandler(ConsumerRecordRecoverer deadLetters, BackOff backOff, MdcPropagation mdcPropagation,
                                            CartMetrics metrics) {
        DefaultErrorHandler handler = new DefaultErrorHandler((record, exception) -> {
            try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
                log.error("Sending {} record key={} partition={} offset={} to {}{}: {}", record.topic(), key(record),
                        record.partition(), record.offset(), record.topic(), DLT_SUFFIX, describe(exception), Redacted.of(exception));
                deadLetters.accept(record, exception);
                metrics.deadLetter(record.topic());
            }
        }, backOff);
        handler.setLogLevel(KafkaException.Level.DEBUG);
        handler.setBackOffFunction((record, exception) ->
                DatabaseFailures.isServerFailure(exception) ? withoutDatabase() : null); // null: the default above
        handler.setRetryListeners((record, exception, attempt) -> {
            try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
                log.warn("{} record key={} partition={} offset={} failed (attempt {}): {}", record.topic(), key(record),
                        record.partition(), record.offset(), attempt, describe(exception));
            }
        });
        handler.addNotRetryableExceptions(JsonProcessingException.class, InvalidCheckoutOutcomeException.class,
                DataIntegrityViolationException.class);
        return handler;
    }

    /** Not checked yet, so escaped. */
    private static String key(ConsumerRecord<?, ?> record) {
        return record.key() == null ? null : LogSanitizer.escape(String.valueOf(record.key()));
    }

    static String describe(Throwable exception) {
        List<String> parts = new ArrayList<>();
        for (Throwable cause = exception; cause != null && parts.size() < 10; cause = cause.getCause()) {
            String part = cause.getClass().getSimpleName();
            if (cause instanceof JsonProcessingException json) {
                JsonLocation at = json.getLocation();
                part += at == null ? "" : " at line " + at.getLineNr() + " column " + at.getColumnNr();
            } else if (cause instanceof InvalidCheckoutOutcomeException) {
                part += ": " + cause.getMessage();
            } else if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                part += "(" + sql.getSQLState() + ")";
            }
            parts.add(part);
        }
        return String.join(" <- ", parts);
    }

    static ExponentialBackOff withoutDatabase() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
        backOff.setMaxInterval(LONGEST_WAIT_WITHOUT_DATABASE_MS);
        return backOff;
    }

    /** 1 + 2 + 4 + 8 + 10 + 10 s. */
    static ExponentialBackOffWithMaxRetries backOff() {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(MAX_RETRIES);
        backOff.setInitialInterval(1_000L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(10_000L);
        return backOff;
    }
}
