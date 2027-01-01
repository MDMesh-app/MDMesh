/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

import java.sql.SQLException;
import java.util.Locale;
import java.util.Set;

/** Reads which constraint PostgreSQL refused a write on. */
public final class SqlErrors {

    public static final String FOREIGN_KEY_VIOLATION = "23503";
    public static final String UNIQUE_VIOLATION = "23505";
    public static final String SERIALIZATION_FAILURE = "40001";

    private SqlErrors() {
    }

    /** True when {@code e} is, or is caused by, a {@link SQLException} with SQL state {@code sqlState}. */
    public static boolean isSqlState(Throwable e, String sqlState) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException && sqlState.equals(((SQLException) t).getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when {@code e} is, or is caused by, a {@code sqlState} error on one of {@code constraints} (lower case).
     * Read from the error's constraint field, which no server language changes (the message text and its quote marks
     * do).
     */
    public static boolean violates(Throwable e, String sqlState, Set<String> constraints) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof PSQLException && sqlState.equals(((PSQLException) t).getSQLState())) {
                ServerErrorMessage server = ((PSQLException) t).getServerErrorMessage();
                return server != null && server.getConstraint() != null
                        && constraints.contains(server.getConstraint().toLowerCase(Locale.ROOT));
            }
        }
        return false;
    }
}
