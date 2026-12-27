package com.dotran.oms.cart.infrastructure.message;

import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import lombok.experimental.UtilityClass;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;

import java.util.Map;

/**
 * The MDC of one Kafka record (a copy of order-service's). {@code requestId} is the one of the whole flow, from the header
 * {@code correlationContext} (ADR 0004), else {@code topic-partition-offset}. Open it first in every listener.
 */
@UtilityClass
public class KafkaMdc {

    public static MdcScope open(ConsumerRecord<?, ?> record, MdcPropagation propagation) {
        MdcScope scope = MdcScope.open()
                .put(MdcKeys.KAFKA_TOPIC, record.topic())
                .put(MdcKeys.KAFKA_PARTITION, record.partition())
                .put(MdcKeys.KAFKA_OFFSET, record.offset());
        Header header = record.headers() == null ? null : record.headers().lastHeader(MdcPropagation.HEADER);
        Map<String, String> propagated = propagation.restore(header == null ? null : header.value());
        propagated.forEach(scope::put);
        if (!propagated.containsKey(MdcKeys.REQUEST_ID)) {
            scope.put(MdcKeys.REQUEST_ID, record.topic() + "-" + record.partition() + "-" + record.offset());
        }
        return scope;
    }
}
