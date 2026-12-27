package com.dotran.oms.cart.infrastructure.persistence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("DatabaseFailures")
class DatabaseFailuresTest {

    private static RuntimeException withState(String state) {
        return new UncategorizedSQLException("save", "SQL", new SQLException("x", state));
    }

    @ParameterizedTest
    @ValueSource(strings = {"55P03", "40P01", "40001", "57014", "53300", "57P01", "57P02", "57P03", "08001", "08006"})
    @DisplayName("timeouts, deadlocks and lost connections are busy")
    void busy(String state) {
        assertThat(DatabaseFailures.isBusy(withState(state))).isTrue();
        assertThat(DatabaseFailures.isBusy(new TransactionSystemException("commit", new SQLException("x", state)))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"23505", "23514", "42703", "22001"})
    @DisplayName("a broken constraint or statement is a fault")
    void fault(String state) {
        assertThat(DatabaseFailures.isBusy(withState(state))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"53300", "57P01", "57P02", "57P03", "08001", "08006", "53100", "53200", "58030"})
    @DisplayName("no connection, a lost one, no room, memory or I/O: the server is the problem, not the work")
    void server(String state) {
        assertThat(DatabaseFailures.isServerFailure(withState(state))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"55P03", "40P01", "40001", "57014", "23505"})
    @DisplayName("a timeout, a deadlock or a broken constraint is not the server's problem")
    void work(String state) {
        assertThat(DatabaseFailures.isServerFailure(withState(state))).isFalse();
        assertThat(DatabaseFailures.isServerFailure(new TransactionTimedOutException("x"))).isFalse();
        assertThat(DatabaseFailures.isBusy(withState("53100"))).as("a full disk is a fault for a customer").isFalse();
        assertThat(DatabaseFailures.isServerFailure(new CannotCreateTransactionException("x"))).isTrue();
        assertThat(DatabaseFailures.isServerFailure(new TransactionSystemException("rollback", new SQLException("closed")))).isTrue();
    }

    @Test
    @DisplayName("no connection, a deadline and a rollback on a closed connection are busy; anything else without a state is a fault")
    void withoutState() {
        assertThat(DatabaseFailures.isBusy(new CannotCreateTransactionException("x"))).isTrue();
        assertThat(DatabaseFailures.isBusy(new TransactionTimedOutException("x"))).isTrue();
        assertThat(DatabaseFailures.isBusy(new CannotGetJdbcConnectionException("x"))).isTrue();
        assertThat(DatabaseFailures.isBusy(new TransactionSystemException("rollback", new SQLException("closed")))).isTrue();
        assertThat(DatabaseFailures.isBusy(new TransactionSystemException("x"))).isFalse();
        assertThat(DatabaseFailures.isBusy(new IllegalStateException(new SQLException("x")))).isFalse();
    }
}
