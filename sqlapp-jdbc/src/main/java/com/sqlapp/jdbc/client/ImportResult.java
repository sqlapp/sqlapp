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

import java.util.List;
import java.util.OptionalLong;

/** What an import did, as far as the database reported it. */
public final class ImportResult {

	/** Collects the facts while the import runs. */
	static final class State {
		ImportOperation operation;
		String table;
		List<String> files = List.of();
		ImportRoute route;
		long readRows;
		Long affectedRows;
		List<String> matchKey = List.of();
		List<String> writtenColumns = List.of();
		List<String> insertOnlyColumns = List.of();
		List<String> missingColumns = List.of();
		String stagingTable;
		boolean stagingTableRemains;
		Boolean directLoad;
		long stagingCommits;
		boolean keyCollationChecked;
		TransactionOutcome outcome = TransactionOutcome.NOT_REQUIRED;
		final List<String> diagnostics = new java.util.ArrayList<>();

		ImportResult result() {
			return new ImportResult(this);
		}
	}

	private final ImportOperation operation;
	private final String table;
	private final List<String> files;
	private final ImportRoute route;
	private final long readRows;
	private final Long affectedRows;
	private final List<String> matchKey;
	private final List<String> writtenColumns;
	private final List<String> insertOnlyColumns;
	private final List<String> missingColumns;
	private final String stagingTable;
	private final boolean stagingTableRemains;
	private final Boolean directLoad;
	private final long stagingCommits;
	private final boolean keyCollationChecked;
	private final TransactionOutcome transactionOutcome;
	private final List<String> diagnostics;

	private ImportResult(final State state) {
		this.operation = state.operation;
		this.table = state.table;
		this.files = List.copyOf(state.files);
		this.route = state.route;
		this.readRows = state.readRows;
		this.affectedRows = state.affectedRows;
		this.matchKey = state.matchKey;
		this.writtenColumns = state.writtenColumns;
		this.insertOnlyColumns = state.insertOnlyColumns;
		this.missingColumns = state.missingColumns;
		this.stagingTable = state.stagingTable;
		this.stagingTableRemains = state.stagingTableRemains;
		this.directLoad = state.directLoad;
		this.stagingCommits = state.stagingCommits;
		this.keyCollationChecked = state.keyCollationChecked;
		this.transactionOutcome = state.outcome;
		this.diagnostics = List.copyOf(state.diagnostics);
	}

	public ImportOperation getOperation() {
		return operation;
	}

	ImportResult withOutcome(final TransactionOutcome outcome) {
		final State copy = new State();
		copy.operation = operation;
		copy.table = table;
		copy.files = files;
		copy.route = route;
		copy.readRows = readRows;
		copy.affectedRows = affectedRows;
		copy.matchKey = matchKey;
		copy.writtenColumns = writtenColumns;
		copy.insertOnlyColumns = insertOnlyColumns;
		copy.missingColumns = missingColumns;
		copy.stagingTable = stagingTable;
		copy.stagingTableRemains = stagingTableRemains;
		copy.directLoad = directLoad;
		copy.stagingCommits = stagingCommits;
		copy.keyCollationChecked = keyCollationChecked;
		copy.outcome = outcome;
		copy.diagnostics.addAll(diagnostics);
		return copy.result();
	}

	/** The target table. */
	public String getTable() {
		return table;
	}

	/** The imported files in execution order; empty for Java bulk input. */
	public List<String> getFiles() {
		return files;
	}

	public ImportRoute getRoute() {
		return route;
	}

	/**
	 * File records validated, or Java records consumed (including an invalid
	 * consumed record on failure).
	 */
	public long getReadRows() {
		return readRows;
	}

	/**
	 * Affected rows as the driver reported them, or empty when unknown. MySQL and
	 * MariaDB can count an updated row twice, and drivers differ in counting rows
	 * that an update left unchanged.
	 */
	public OptionalLong getAffectedRows() {
		return affectedRows == null ? OptionalLong.empty() : OptionalLong.of(affectedRows);
	}

	/** Columns by which records match rows; empty for an insert. */
	public List<String> getMatchKey() {
		return matchKey;
	}

	/**
	 * Target columns present in the file; the union across named object records.
	 */
	public List<String> getWrittenColumns() {
		return writtenColumns;
	}

	/** Columns of the file that were used for new rows only. */
	public List<String> getInsertOnlyColumns() {
		return insertOnlyColumns;
	}

	/**
	 * Writable target columns absent from the file (from every named object
	 * record).
	 */
	public List<String> getMissingColumns() {
		return missingColumns;
	}

	/** The staging table as written in SQL, or null without one. */
	public String getStagingTable() {
		return stagingTable;
	}

	/** Whether the staging table, or rows in it, may still exist. */
	public boolean isStagingTableRemaining() {
		return stagingTableRemains;
	}

	/**
	 * Whether the staging table was loaded with the direct load of the database.
	 */
	public boolean isDirectLoad() {
		return Boolean.TRUE.equals(directLoad);
	}

	/** Commits while the staging table was loaded with JDBC batches. */
	public long getStagingCommits() {
		return stagingCommits;
	}

	/**
	 * Whether duplicate keys were also checked with the collation of the database.
	 * Without a staging table only equal Java values are found.
	 */
	public boolean isKeyCollationChecked() {
		return keyCollationChecked;
	}

	/**
	 * How the transaction that changes the target ended. NOT_REQUIRED means that
	 * the target was not changed.
	 */
	public TransactionOutcome getTransactionOutcome() {
		return transactionOutcome;
	}

	/** Why a route was chosen and other notes. */
	public List<String> getDiagnostics() {
		return diagnostics;
	}

	@Override
	public String toString() {
		return operation + " " + table + " by " + route + ": read " + readRows + ", affected "
				+ (affectedRows == null ? "unknown" : affectedRows) + ", " + transactionOutcome;
	}
}
