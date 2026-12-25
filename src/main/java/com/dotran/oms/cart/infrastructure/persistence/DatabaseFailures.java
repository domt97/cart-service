package com.dotran.oms.cart.infrastructure.persistence;

import lombok.experimental.UtilityClass;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;
import java.util.Set;

/** Which database failures may pass on the next try. By SQL state: Spring's exception types differ by driver path. */
@UtilityClass
public class DatabaseFailures {

    /** Lock timeout, deadlock, serialization, cancelled statement (a timeout), too many connections, server stopping. */
    private static final Set<String> BUSY = Set.of("55P03", "40P01", "40001", "57014", "53300", "57P01", "57P02", "57P03");
    /** Class 08: the connection could not be made or was lost. */
    private static final String CONNECTION = "08";

    /** The database is busy or not reachable: a lock, statement or transaction timeout, or no connection. */
    public static boolean isBusy(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransactionTimedOutException || cause instanceof CannotCreateTransactionException
                    || cause instanceof CannotGetJdbcConnectionException || endedOnClosedConnection(cause)) {
                return true;
            }
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && (BUSY.contains(sql.getSQLState()) || sql.getSQLState().startsWith(CONNECTION))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The connection died inside a transaction, so its rollback failed too, and that failure replaces the first one: a
     * {@link TransactionException} over Hikari's "Connection is closed", an {@link SQLException} without SQL state.
     */
    private static boolean endedOnClosedConnection(Throwable failure) {
        return failure instanceof TransactionException && failure.getCause() instanceof SQLException sql
                && sql.getSQLState() == null;
    }
}
