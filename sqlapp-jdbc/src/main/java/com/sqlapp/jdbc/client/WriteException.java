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
 * Failure of an object write, of {@link SqlStatement#update()} or of ending a
 * transaction. For an object write the result holds the entries executed before
 * the failure, the strategy and the transaction outcome: rolled back for an
 * owned transaction, pending for a caller- or Spring-managed one, which the
 * caller must roll back.
 */
public class WriteException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	/** Why the write failed. */
	public enum Reason {
		/** Invalid input detected before any DML, such as a null key. */
		INVALID_INPUT,
		/** A dialect, version or option combination that cannot run safely. */
		UNSUPPORTED,
		/** More than one row, or a count violating {@link WriteOptions#expectOne()}. */
		UNEXPECTED_COUNT,
		/**
		 * An update or delete of a type with a version property ({@link DbVersion})
		 * matched no row: another transaction changed or deleted it. Read the row again
		 * before retrying.
		 */
		VERSION_CONFLICT,
		/** A JDBC failure, including a failed batch entry. */
		EXECUTION_FAILED,
		/** Generated values could not be read or written back. */
		GENERATED_VALUES,
		/**
		 * A session setting the client changed, SQL Server IDENTITY_INSERT, could not
		 * be restored. An owned connection was discarded; the owner of a borrowed
		 * connection must reset or discard it.
		 */
		SESSION_STATE,
		/** The transaction prerequisite of the connection is not met. */
		TRANSACTION_REQUIRED,
		/** Commit failed; the final transaction state is unknown. */
		COMMIT_FAILED,
		/**
		 * Rollback failed; attached as a suppressed exception to the original failure.
		 */
		ROLLBACK_FAILED,
		/**
		 * The write itself completed, but restoring or releasing the connection failed
		 * afterwards; the result keeps the transaction outcome.
		 */
		CLEANUP_FAILED
	}

	private final Reason reason;
	private transient WriteResult<?> result;
	private TransactionOutcome transactionOutcome;

	public WriteException(final String message, final Reason reason, final WriteResult<?> result,
			final Throwable cause) {
		super(message, cause);
		this.reason = reason;
		this.transactionOutcome = result == null || result.getTransactionOutcome() == null
				? TransactionOutcome.NOT_REQUIRED
				: result.getTransactionOutcome();
		this.result = result != null && result.getTransactionOutcome() == null ? result.withOutcome(transactionOutcome)
				: result;
	}

	/** Failure of a SQL statement, which has no result. */
	WriteException(final String sourceIdentity, final String message, final Reason reason, final Throwable cause) {
		super(message, sourceIdentity, cause);
		this.reason = reason;
		this.result = null;
		this.transactionOutcome = TransactionOutcome.NOT_REQUIRED;
	}

	public Reason getReason() {
		return reason;
	}

	@Override
	String failureMessage() {
		return super.failureMessage() + pendingTransactionMessage() + (result == null ? "" : " [" + result + "]");
	}

	/**
	 * Transaction state when this failure leaves the client. A write originating in
	 * an owned inTransaction callback is initially PENDING; when that transaction
	 * ends, the same exception and its partial result are updated to its final
	 * state. Failures from independent transactions retain their own state.
	 * External transaction owners must resolve PENDING themselves.
	 */
	public TransactionOutcome getTransactionOutcome() {
		return transactionOutcome;
	}

	/**
	 * Updates the failure without replacing its identity, SQL or driver evidence.
	 */
	static <T extends Throwable> T withOutcome(final T failure, final TransactionOutcome outcome) {
		if (failure instanceof final WriteException e) {
			e.finishTransaction(outcome);
		}
		return failure;
	}

	@Override
	TransactionOutcome failureOutcome() {
		return transactionOutcome;
	}

	@Override
	void finishTransaction(final TransactionOutcome outcome) {
		transactionOutcome = outcome;
		if (result != null) {
			result = result.withOutcome(outcome);
		}
	}

	/**
	 * Partial result; null when the failure happened before planning, and for
	 * {@link SqlStatement#update()} and transactions.
	 */
	public WriteResult<?> getResult() {
		return result;
	}
}
