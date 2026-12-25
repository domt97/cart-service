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

    private final TransactionTemplate write;
    private final TransactionTemplate read;

    public CartTransactions(PlatformTransactionManager manager) {
        write = template(manager, false);
        read = template(manager, true);
    }

    private static TransactionTemplate template(PlatformTransactionManager manager, boolean readOnly) {
        TransactionTemplate template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setTimeout(TIMEOUT_SECONDS);
        template.setReadOnly(readOnly);
        return template;
    }

    <T> T write(Supplier<T> work) {
        return write.execute(status -> work.get());
    }

    <T> T read(Supplier<T> work) {
        return read.execute(status -> work.get());
    }
}
