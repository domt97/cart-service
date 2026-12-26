package com.dotran.oms.cart.infrastructure.config;

import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** What the reply listeners need. Their switch, {@code app.checkout.replies.enabled}, also decides about their dead-letter topics. */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class MessagingConfig {

    /** Read as the listeners read it: anything but {@code true} is off, and must show. */
    MessagingConfig(@Value("${app.checkout.replies.enabled}") String replies) {
        if (!Boolean.parseBoolean(replies)) {
            log.warn("CHECKOUT_REPLIES_ENABLED is not true: order-service's answers are not read, a cart that is being ordered stays locked");
        }
    }

    /** Its mapper never quotes the record in an error message: a reply names what the customer wanted to buy. */
    @Bean
    OutboxPayloadDecoder outboxPayloadDecoder(ObjectMapper objectMapper) {
        return new OutboxPayloadDecoder(withoutSourceInErrors(objectMapper));
    }

    @SuppressWarnings("deprecation") // works on every 2.x; StreamReadFeature needs a new JsonFactory
    static ObjectMapper withoutSourceInErrors(ObjectMapper objectMapper) {
        ObjectMapper copy = objectMapper.copy();
        copy.configure(JsonParser.Feature.INCLUDE_SOURCE_IN_LOCATION, false);
        return copy;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "app.checkout.replies.enabled", havingValue = "true")
    static class DeadLetterTopics {

        @Bean
        NewTopic checkoutPlacedDeadLetterTopic(@Value("${app.kafka.dlt-replicas}") int replicas) {
            return deadLetters("CheckoutPlaced", replicas);
        }

        @Bean
        NewTopic checkoutRejectedDeadLetterTopic(@Value("${app.kafka.dlt-replicas}") int replicas) {
            return deadLetters("CheckoutRejected", replicas);
        }

        private static NewTopic deadLetters(String topic, int replicas) {
            return TopicBuilder.name(topic + KafkaErrorHandlingConfig.DLT_SUFFIX).partitions(1).replicas(replicas).build();
        }
    }
}
