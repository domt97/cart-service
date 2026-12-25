package com.dotran.oms.cart.infrastructure.logging;

import java.sql.SQLException;

/**
 * A copy of a throwable chain for the log: class names, SQL states and stack frames, no message (one can quote a
 * body or a row) and nothing suppressed.
 */
public final class Redacted extends RuntimeException {

    private static final int MAX_CAUSES = 8;

    /** The cause goes in here: {@code initCause} is refused once this constructor was given one, even null. */
    private Redacted(String text, Throwable cause) {
        super(text, cause, false, true);
    }

    public static Redacted of(Throwable failure) {
        return copy(failure, 0);
    }

    private static Redacted copy(Throwable failure, int depth) {
        String state = failure instanceof SQLException sql && sql.getSQLState() != null ? "(" + sql.getSQLState() + ")" : "";
        Throwable cause = failure.getCause() == null || depth == MAX_CAUSES ? null : copy(failure.getCause(), depth + 1);
        Redacted copy = new Redacted(failure.getClass().getName() + state, cause);
        copy.setStackTrace(failure.getStackTrace());
        return copy;
    }

    @Override
    public String toString() {
        return getMessage();
    }
}
