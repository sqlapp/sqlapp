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

import java.sql.Connection;

/**
 * The connection of one {@link SqlappJdbcClient#inTransaction} callback, seen
 * by the callback's client as a borrowed connection. It records a failed write,
 * so that the transaction is not committed when the callback catches the
 * failure.
 */
final class TransactionScope implements ConnectionProvider, ConnectionProvider.ConnectionLease {

	private final Connection connection;
	private final Thread owner = Thread.currentThread();
	private boolean active = true;
	private Throwable failure;
	private boolean sessionStateUnknown;
	private final java.util.Set<SqlappJdbcException> writeFailures = java.util.Collections
			.newSetFromMap(new java.util.IdentityHashMap<>());

	TransactionScope(final Connection connection) {
		this.connection = connection;
	}

	@Override
	public ConnectionLease acquire() {
		if (!active) {
			throw new IllegalStateException("Use the transaction's client only inside its callback");
		}
		if (Thread.currentThread() != owner) {
			throw new IllegalStateException("The transaction's client must be used on the thread that started it");
		}
		return this;
	}

	@Override
	public Connection connection() {
		return connection;
	}

	/** False: only {@link SqlappJdbcClient#inTransaction} ends the transaction. */
	@Override
	public boolean ownsTransaction() {
		return false;
	}

	@Override
	public void release() {
		// Released when the transaction ends.
	}

	@Override
	public void discard() {
		// Decided when the transaction ends.
	}

	/** Records the failure of a write on this connection; the first one is kept. */
	void writeFailed(final Throwable cause, final boolean unknownSessionState) {
		if (failure == null) {
			failure = cause;
		}
		sessionStateUnknown |= unknownSessionState;
		if (cause instanceof final SqlappJdbcException e && e.belongsTo(this)
				&& e.failureOutcome() == TransactionOutcome.PENDING) {
			writeFailures.add(e);
		}
	}

	/** The first failed write, or null. */
	Throwable failure() {
		return failure;
	}

	boolean isSessionStateUnknown() {
		return sessionStateUnknown;
	}

	void close() {
		active = false;
	}

	void finish(final TransactionOutcome outcome) {
		writeFailures.stream().filter(e -> e.failureOutcome() == TransactionOutcome.PENDING)
				.forEach(e -> e.finishTransaction(outcome));
	}
}
