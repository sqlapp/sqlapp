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
 * An import that was refused or failed. After a failure {@link #getResult()}
 * tells how far it got and how the transaction ended. Check the target before
 * repeating an import whose outcome is {@link TransactionOutcome#UNKNOWN}.
 */
public class ImportException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	/** Why the import failed. */
	public enum Reason {
		/** The combination of database, table and settings cannot run safely. */
		UNSUPPORTED,
		/** The transaction prerequisite of the connection is not met. */
		TRANSACTION_REQUIRED,
		/** The file cannot be read. */
		FILE,
		/** The file changed between validation and loading. */
		FILE_CHANGED,
		/** The database treats two keys of the file as equal. */
		DUPLICATE_KEY,
		/** A JDBC failure. */
		EXECUTION_FAILED,
		/** The final commit failed; whether the target changed is unknown. */
		COMMIT_FAILED,
		/** The target was changed as requested, but cleaning up failed. */
		CLEANUP_FAILED,
		/** A Java source, getter or source close failed. */
		SOURCE,
		/**
		 * A Java record failed validation during consumption; earlier batches may have
		 * executed.
		 */
		VALIDATION,
		/**
		 * An {@link ImportValueValidator} threw a runtime exception during validation.
		 */
		VALIDATOR_FAILED
	}

	private final Reason reason;
	private transient ImportResult result;

	ImportException(final String message, final Reason reason, final ImportResult result, final Throwable cause) {
		super(message, cause);
		this.reason = reason;
		this.result = result;
	}

	public Reason getReason() {
		return reason;
	}

	@Override
	String failureMessage() {
		return super.failureMessage() + pendingTransactionMessage();
	}

	@Override
	TransactionOutcome failureOutcome() {
		return result == null ? TransactionOutcome.NOT_REQUIRED : result.getTransactionOutcome();
	}

	@Override
	void finishTransaction(final TransactionOutcome outcome) {
		if (result != null) {
			result = result.withOutcome(outcome);
		}
	}

	/**
	 * The state at the failure; null when nothing was started. A PENDING result
	 * originating in an owned inTransaction callback is finalized when that
	 * transaction ends; previously obtained result snapshots remain unchanged.
	 */
	public ImportResult getResult() {
		return result;
	}
}
