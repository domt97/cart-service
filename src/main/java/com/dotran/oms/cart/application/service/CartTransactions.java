package com.dotran.oms.cart.application.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/**
 * The transactions of the use cases. Not {@code @Transactional}: an add calls another service between two of them, and a
 * refusal must often be thrown after the commit, because closing an overdue cart is kept. READ COMMITTED is required: after
 * waiting for a lock or a unique index, the next statement must see what the other transaction committed.
 */
@Component
public class CartTransactions {

    static final int TIMEOUT_SECONDS = 5;
    /** Nobody waits for a batch of the housekeeping. */
    static final int BATCH_TIMEOUT_SECONDS = 10;

    private final TransactionTemplate write;
    private final TransactionTemplate read;
    private final TransactionTemplate batch;

    public CartTransactions(PlatformTransactionManager manager) {
        write = template(manager, false, TIMEOUT_SECONDS);
        read = template(manager, true, TIMEOUT_SECONDS);
        batch = template(manager, false, BATCH_TIMEOUT_SECONDS);
    }

    private static TransactionTemplate template(PlatformTransactionManager manager, boolean readOnly, int seconds) {
        TransactionTemplate template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setTimeout(seconds);
        template.setReadOnly(readOnly);
        return template;
    }

    <T> T write(Supplier<T> work) {
        return write.execute(status -> work.get());
    }

    <T> T batch(Supplier<T> work) {
        return batch.execute(status -> work.get());
    }

    <T> T read(Supplier<T> work) {
        return read.execute(status -> work.get());
    }
}
