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

    /** Lock timeout, deadlock, serialization, cancelled statement (a timeout). */
    private static final Set<String> WAITED_TOO_LONG = Set.of("55P03", "40P01", "40001", "57014");
    /** Too many connections, server stopping or starting. */
    private static final Set<String> NO_CONNECTION = Set.of("53300", "57P01", "57P02", "57P03");
    /** Class 08: the connection could not be made or was lost. */
    private static final String CONNECTION = "08";
    /** Class 53: disk full, out of memory. */
    private static final String NO_RESOURCES = "53";
    /** Class 58: I/O error. */
    private static final String SYSTEM_ERROR = "58";

    /** The database is busy or not reachable: a lock, statement or transaction timeout, or no connection. */
    public static boolean isBusy(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransactionTimedOutException
                    || cause instanceof SQLException sql && sql.getSQLState() != null && WAITED_TOO_LONG.contains(sql.getSQLState())) {
                return true;
            }
        }
        return isConnectionFailure(failure);
    }

    /**
     * The server is the problem and not the work, so trying again is right however long it takes: no connection, or no room, memory or
     * I/O. The last three are not {@link #isBusy}: a customer who waits is not helped by trying again in a second.
     */
    public static boolean isServerFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && (sql.getSQLState().startsWith(NO_RESOURCES) || sql.getSQLState().startsWith(SYSTEM_ERROR))) {
                return true;
            }
        }
        return isConnectionFailure(failure);
    }

    /**
     * No connection could be had, or it was lost. A commit that ended this way may have happened, so whoever tries again must be safe
     * to repeat.
     */
    private static boolean isConnectionFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CannotCreateTransactionException || cause instanceof CannotGetJdbcConnectionException
                    || endedOnClosedConnection(cause)) {
                return true;
            }
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && (NO_CONNECTION.contains(sql.getSQLState()) || sql.getSQLState().startsWith(CONNECTION))) {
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
