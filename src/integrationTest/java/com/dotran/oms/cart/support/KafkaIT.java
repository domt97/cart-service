package com.dotran.oms.cart.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * With the reply listeners on, against a real Kafka. The topics exist before the service starts, as the {@code development} repo makes them.
 * The context is closed after each class: its listeners would take records of the next class, which has the same groups.
 */
@DirtiesContext
@TestPropertySource(properties = "app.checkout.replies.enabled=true")
public abstract class KafkaIT extends PostgresIT {

    protected static final ObjectMapper JSON = new ObjectMapper();
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:3.9.1");
    private static final KafkaProducer<String, String> PRODUCER;

    static {
        KAFKA.start(); // once per JVM
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("CheckoutPlaced", 3, (short) 1), new NewTopic("CheckoutRejected", 3, (short) 1)))
                    .all().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        PRODUCER = new KafkaProducer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()), new StringSerializer(), new StringSerializer());
    }

    @DynamicPropertySource
    static void kafka(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    protected static ObjectNode reply(String type, UUID customerId, UUID cartId, long version) {
        return JSON.createObjectNode().put("eventId", UUID.randomUUID().toString()).put("eventType", type)
                .put("occurredAt", "2026-12-26T03:00:00Z").put("causationId", UUID.randomUUID().toString())
                .put("customerId", customerId.toString()).put("cartId", cartId.toString()).put("cartVersion", version)
                .put("checkoutId", UUID.randomUUID().toString());
    }

    /** As Debezium publishes it: the payload as a JSON string, the correlation context as a header. */
    protected static void publish(String topic, UUID cartId, ObjectNode reply) {
        try {
            publish(topic, cartId, JSON.writeValueAsString(reply.toString()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected static void publish(String topic, UUID cartId, String value) {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, cartId.toString(), value);
        record.headers().add("correlationContext", "{\"requestId\":\"flow-of-the-test\"}".getBytes(StandardCharsets.UTF_8));
        try {
            PRODUCER.send(record).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the dead-letter topic holds for this cart. */
    protected static List<ConsumerRecord<String, String>> deadLetters(String topic, UUID cartId) {
        TopicPartition partition = new TopicPartition(topic + ".DLT", 0);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            long end = consumer.endOffsets(List.of(partition)).get(partition);
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            while (consumer.position(partition) < end) {
                consumer.poll(Duration.ofMillis(200)).forEach(record -> {
                    if (cartId.toString().equals(record.key())) {
                        found.add(record);
                    }
                });
            }
            return found;
        }
    }

    protected static void await(String what, Duration limit, BooleanSupplier done) {
        long end = System.nanoTime() + limit.toNanos();
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("not in time: " + what);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    protected String cartStatus(CartClient customer) {
        return jdbc.queryForObject("SELECT status || version FROM carts WHERE customer_id = ?", String.class, customer.id);
    }
}
