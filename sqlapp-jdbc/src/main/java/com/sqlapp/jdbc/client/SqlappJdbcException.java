/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

/**
 * Unchecked failure raised by the sqlapp-jdbc client.
 * <p>
 * JDBC failures keep their {@link java.sql.SQLException} as the cause. The
 * message names the SQL source (inline text or resource path) when known. It
 * does not repeat the SQL; {@link #getSql()} returns it. The message of a
 * driver is included and can contain SQL and data values, so do not show
 * exception messages to the users of an application.
 * </p>
 */
public class SqlappJdbcException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final String sourceIdentity;
	private String sql;
	private transient java.lang.ref.WeakReference<ConnectionProvider.ConnectionLease> transactionLease;

	public SqlappJdbcException(final String message) {
		this(message, null, null);
	}

	public SqlappJdbcException(final String message, final Throwable cause) {
		this(message, null, cause);
	}

	public SqlappJdbcException(final String message, final String sourceIdentity, final Throwable cause) {
		super(sourceIdentity == null ? message : message + " [source=" + sourceIdentity + "]", cause);
		this.sourceIdentity = sourceIdentity;
	}

	/**
	 * The SQL source, such as {@code text} or {@code resource:employee/search.sql},
	 * or null when unknown.
	 */
	public String getSourceIdentity() {
		return sourceIdentity;
	}

	/**
	 * The SQL of the failed statement with {@code ?} for bind values, or null when
	 * no statement was involved or it is unknown, as for tree writes, bulk input
	 * and file imports. Bind values are never included, but literals and
	 * replacements written into the SQL are: treat the text as internal
	 * information.
	 */
	public String getSql() {
		return sql;
	}

	/** The message; it says when {@link #getSql()} has the SQL. */
	@Override
	public String getMessage() {
		return sql == null ? failureMessage() : failureMessage() + " (getSql() returns the SQL)";
	}

	/** The failure details, before the common SQL suffix. */
	String failureMessage() {
		return super.getMessage();
	}

	/** Failure details without transaction-state or SQL suffixes. */
	final String originalFailureMessage() {
		return super.getMessage();
	}

	/**
	 * Records the origin once; propagating through another transaction never
	 * changes it.
	 */
	boolean bindTransaction(final ConnectionProvider.ConnectionLease lease) {
		if (transactionLease == null) {
			transactionLease = new java.lang.ref.WeakReference<>(lease);
			return true;
		}
		return false;
	}

	boolean belongsTo(final ConnectionProvider.ConnectionLease lease) {
		return transactionLease != null && transactionLease.get() == lease;
	}

	/** Overridden by failures that retain transaction state. */
	TransactionOutcome failureOutcome() {
		return null;
	}

	void finishTransaction(final TransactionOutcome outcome) {
		// Failures without transaction state have nothing to finalize.
	}

	String pendingTransactionMessage() {
		return failureOutcome() == TransactionOutcome.PENDING ? "; the caller must roll back its transaction" : "";
	}

	/** Adds the SQL to a client failure that has none; returns the failure. */
	static <E extends Throwable> E withSql(final E failure, final String sql) {
		if (failure instanceof final SqlappJdbcException e && e.sql == null) {
			e.sql = sql;
		}
		return failure;
	}
}
