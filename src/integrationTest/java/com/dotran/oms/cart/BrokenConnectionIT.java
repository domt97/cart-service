package com.dotran.oms.cart;

import com.dotran.oms.cart.infrastructure.persistence.DatabaseFailures;
import com.dotran.oms.cart.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * What a connection that dies inside a transaction looks like for real: {@code socketTimeout} ends the statement, the rollback
 * fails too and hides the first failure. It must count as busy (503), not as a fault (500).
 */
@TestPropertySource(properties = "spring.datasource.hikari.data-source-properties.socketTimeout=1")
@DisplayName("A dead database connection")
class BrokenConnectionIT extends PostgresIT {

    @Autowired
    private PlatformTransactionManager transactions;

    @Test
    @DisplayName("dying in a statement of a transaction is busy; afterwards the service works again")
    void inTransaction() {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        Throwable failure = catchThrowable(() -> tx.executeWithoutResult(open -> {
            jdbc.queryForObject("SELECT 1", Integer.class);
            whileFrozen(() -> jdbc.queryForObject("SELECT 1", Integer.class));
        }));

        assertThat(failure).as("the rollback's failure hides the first one").isInstanceOf(TransactionException.class);
        assertThat(failure.getCause()).isInstanceOfSatisfying(SQLException.class,
                cause -> assertThat(cause.getSQLState()).isNull());
        assertThat(DatabaseFailures.isBusy(failure)).isTrue();
        assertThat(jdbc.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("dying before the commit is busy too")
    void beforeCommit() {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        try {
            Throwable failure = catchThrowable(() -> tx.executeWithoutResult(open -> {
                jdbc.queryForObject("SELECT 1", Integer.class);
                freeze();
            }));
            assertThat(failure).isNotNull();
            assertThat(DatabaseFailures.isBusy(failure)).as("busy: %s", failure).isTrue();
        } finally {
            unfreeze();
        }
    }
}
