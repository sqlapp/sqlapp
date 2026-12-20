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

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.NativeUpsertStrategy;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.BulkInsertExecutor;
import com.sqlapp.jdbc.bulk.BulkInsertMethod;
import com.sqlapp.jdbc.bulk.BulkInsertResolver;
import com.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import com.sqlapp.jdbc.bulk.BulkUpsertOption;
import com.sqlapp.jdbc.bulk.BulkUpsertResolver;
import com.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;
import com.sqlapp.jdbc.bulk.StagedBulkUpsert;
import com.sqlapp.jdbc.bulk.StagingBulkUpsertExecutor;

/** One validation or execution of a {@link FileImport}. */
final class ImportRunner {

	/** What a failure means for the target. */
	private enum Phase {
		/** The target was not changed. */
		STAGING,
		/** The target transaction is open. */
		TARGET,
		/** The answer to the final commit is outstanding. */
		COMMIT,
		/** The target transaction is committed. */
		CLEANUP
	}

	private final SqlappJdbcClient client;
	private final FileImport settings;
	private final ImportOperation operation;
	private final ImportFormat format;
	private final String file;
	private final ImportColumns columns;
	private final ImportResult.State state = new ImportResult.State();
	private Dialect dialect;
	private BulkInsertExecutor insert;
	private BulkUpsertExecutor upsert;
	private ImportReader.Line header;
	private List<ImportError> headerErrors;
	private String fingerprint;

	ImportRunner(final SqlappJdbcClient client, final FileImport settings, final ImportOperation operation) {
		this.client = client;
		this.settings = settings;
		this.operation = operation;
		this.file = String.valueOf(settings.path().getFileName());
		this.format = settings.format();
		final EntityBinding binding = client.binding(settings.type());
		if (settings.stagingTable() != null && settings.staging() == StagingMode.NONE) {
			throw new IllegalArgumentException("stagingTable contradicts StagingMode.NONE");
		}
		this.columns = new ImportColumns(binding, settings, operation);
		state.operation = operation;
		state.table = binding.tableIdentity();
		state.matchKey = columns.matchKey();
	}

	private ImportReader open() throws IOException {
		return new DelimitedReader(settings.path(), settings.charset(), format);
	}

	// ---- validation
	// ------------------------------------------------------------------

	ImportReport validate() {
		prepare(false);
		return check();
	}

	/** Reads the header and selects the route, before any record is read. */
	private void prepare(final boolean forWrite) {
		client.withConnection("import:" + state.table, forWrite, lease -> {
			final boolean owns = lease.ownsTransaction();
			if (forWrite && !owns && lease.connection().getAutoCommit()) {
				throw new ImportException(
						"An import on a borrowed connection requires auto-commit disabled so the"
								+ " caller controls the transaction; start a transaction before importing",
						ImportException.Reason.TRANSACTION_REQUIRED, null, null);
			}
			dialect = client.dialect(lease);
			readHeader();
			if (headerErrors.isEmpty()) {
				selectRoute(lease.connection(), owns);
			}
			return null;
		});
	}

	private void readHeader() {
		try (ImportReader reader = open()) {
			header = reader.read();
			headerErrors = header == null
					? List.of(new ImportError(file, 1, null, null, ImportError.Code.MALFORMED,
							"The file is empty; the first line must name the columns", null))
					: columns.header(header, file, dialect);
		} catch (final ImportReader.MalformedException e) {
			headerErrors = List.of(malformed(e));
		} catch (final IOException e) {
			throw unreadable(e);
		}
		state.writtenColumns = List.copyOf(columns.written());
		state.insertOnlyColumns = List.copyOf(columns.insertOnly());
		state.missingColumns = List.copyOf(columns.missing());
	}

	private ImportException unreadable(final IOException e) {
		return new ImportException("Cannot read " + settings.path() + ": " + e, ImportException.Reason.FILE, null, e);
	}

	private ImportError malformed(final ImportReader.MalformedException e) {
		return new ImportError(file, e.line(), null, null, ImportError.Code.MALFORMED, e.getMessage(), null);
	}

	private ImportReport check() {
		if (!headerErrors.isEmpty()) {
			return new ImportReport(file, operation, limit(headerErrors), 0, false);
		}
		final List<ImportError> errors = new ArrayList<>();
		final Map<Object, Long> keys = new HashMap<>();
		final Table table = columns.projection();
		long rows = 0;
		try (ImportReader reader = open()) {
			// The columns were assigned by the header that was read first.
			if (!header.equals(reader.read())) {
				throw new ImportException(settings.path() + " changed while it was read; its header is different now",
						ImportException.Reason.FILE_CHANGED, null, null);
			}
			while (errors.size() < settings.maxErrors()) {
				final ImportReader.Line line = reader.read();
				if (line == null) {
					fingerprint = reader.fingerprint();
					state.readRows = rows;
					return new ImportReport(file, operation, errors, rows, true);
				}
				if (!ImportRows.isBlank(line, columns)) {
					rows++;
					check(line, table.newRow(), keys, errors);
				}
			}
		} catch (final ImportReader.MalformedException e) {
			errors.add(malformed(e));
		} catch (final IOException e) {
			throw unreadable(e);
		}
		return new ImportReport(file, operation, limit(errors), rows, false);
	}

	private List<ImportError> limit(final List<ImportError> errors) {
		return errors.subList(0, Math.min(errors.size(), settings.maxErrors()));
	}

	private void check(final ImportReader.Line line, final Row row, final Map<Object, Long> keys,
			final List<ImportError> errors) {
		final List<ImportColumns.Field> fields = columns.fields();
		if (line.values().size() != fields.size()) {
			errors.add(new ImportError(file, line.number(), null, null, ImportError.Code.FIELD_COUNT,
					line.values().size() + " fields; the header has " + fields.size(), null));
			return;
		}
		final int before = errors.size();
		for (int i = 0; i < fields.size(); i++) {
			final ImportColumns.Field field = fields.get(i);
			if (field.column() == null) {
				continue;
			}
			final Object read = line.values().get(i);
			final Object value = field.values().normalize(read);
			ImportError.Code code = null;
			String detail = null;
			if (field.required() && field.values().isNull(value)) {
				code = ImportError.Code.NULL_VALUE;
				detail = "The column needs a value";
			} else {
				try {
					field.values().put(row, value);
				} catch (final ImportValues.InvalidException e) {
					code = e.code();
					detail = e.getMessage();
				}
			}
			if (code != null) {
				errors.add(new ImportError(file, line.number(), field.header(), field.column().getName(), code, detail,
						read == null ? null : read.toString()));
			}
		}
		if (errors.size() > before || columns.checkedKey().isEmpty()) {
			return;
		}
		final List<Object> key = columns.checkedKey().stream().map(name -> comparable(row.get(name))).toList();
		final Long first = keys.putIfAbsent(key, line.number());
		if (first != null) {
			errors.add(new ImportError(file, line.number(), null, String.join(", ", columns.checkedKey()),
					ImportError.Code.DUPLICATE_KEY, "Same key as the record at line " + first, String.valueOf(key)));
		}
	}

	/** Values that are equal for a database but not for Java. */
	private static Object comparable(final Object value) {
		return value instanceof final BigDecimal decimal
				? decimal.signum() == 0 ? BigDecimal.ZERO : decimal.stripTrailingZeros()
				: value instanceof final byte[] bytes ? ByteBuffer.wrap(bytes) : value;
	}

	// ---- route
	// ---------------------------------------------------------------------------

	/** Selects the route or refuses the import. */
	private void selectRoute(final Connection connection, final boolean owns) throws SQLException {
		insert = BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO);
		if (!insert.supportsCallerTransactionAtomicity() || !connection.getMetaData().supportsTransactions()) {
			throw ImportColumns.unsupported(dialect + " cannot undo a failed load; the import is refused");
		}
		try {
			insert.verifyTransactional(connection, columns.table());
		} catch (final SQLException e) {
			throw new ImportException(
					"Cannot confirm that changes of " + state.table + " can be rolled back: " + e.getMessage(),
					ImportException.Reason.UNSUPPORTED, null, e);
		}
		final boolean required = settings.staging() == StagingMode.REQUIRED || settings.stagingTable() != null;
		state.route = operation == ImportOperation.INSERT ? insertRoute(required)
				: upsertRoute(connection, required, owns);
		if (settings.stagingCommitRows() != null) {
			if (state.route != ImportRoute.STAGING) {
				throw ImportColumns.unsupported("stagingCommitRows needs a staging table, but the import runs by "
						+ state.route + "; use staging(StagingMode.REQUIRED) or remove the setting");
			}
			if (!owns) {
				throw ImportColumns.unsupported(
						"stagingCommitRows would commit the work of the surrounding transaction; remove the setting");
			}
		}
	}

	private ImportRoute insertRoute(final boolean required) {
		if (required) {
			throw ImportColumns.unsupported("insert does not support a staging table yet");
		}
		if (insert.getClass() != JdbcBatchBulkInsertExecutor.class) {
			return ImportRoute.BULK_INSERT;
		}
		refuseIdentitySetting();
		state.diagnostics.add(dialect + " has no bulk insert provider");
		return ImportRoute.JDBC_BATCH;
	}

	private ImportRoute upsertRoute(final Connection connection, final boolean required, final boolean owns)
			throws SQLException {
		upsert = BulkUpsertResolver.find(dialect).orElse(null);
		final boolean staging = upsert instanceof StagingBulkUpsertExecutor;
		final boolean joins = upsert != null && upsert.supportsCallerTransactionAtomicity();
		if (required) {
			if (!staging) {
				throw ImportColumns.unsupported("A staging table is not supported for " + dialect);
			}
			if (!joins && !owns && settings.stagingTable() == null) {
				throw ImportColumns.unsupported("Creating a staging table commits on " + dialect
						+ ", which would end the surrounding transaction; run the import outside a transaction or name an"
						+ " existing table with stagingTable(...)");
			}
		}
		final boolean allowed = settings.staging() != StagingMode.NONE || !staging;
		final String unavailable = staging && allowed && settings.stagingTable() == null
				? ((StagingBulkUpsertExecutor) upsert).stagingUnavailable(connection).orElse(null)
				: null;
		if (required) {
			if (unavailable != null) {
				throw ImportColumns.unsupported("A staging table cannot be created on " + dialect + ": " + unavailable);
			}
			return ImportRoute.STAGING;
		}
		if (joins && allowed && unavailable == null) {
			return staging ? ImportRoute.STAGING : ImportRoute.BULK_UPSERT;
		}
		state.diagnostics.add(upsert == null ? dialect + " has no bulk upsert provider"
				: !allowed ? "The bulk upsert of " + dialect + " needs a staging table, which is turned off"
						: unavailable != null ? "No staging table on " + dialect + ": " + unavailable
								: "The bulk upsert of " + dialect + " cannot join a transaction");
		if (operation == ImportOperation.MERGE) {
			checkNativeUpsert();
		}
		// Reports SQL that the dialect cannot generate before the records are read.
		ImportBatch.node(dialect, columns, operation);
		return ImportRoute.JDBC_BATCH;
	}

	private void checkNativeUpsert() {
		final NativeUpsertStrategy strategy = dialect.getNativeUpsertStrategy();
		if (strategy == null) {
			throw ImportColumns.unsupported(dialect + " has no verified native UPSERT to merge with");
		}
		final int keys = EntityWriter.uniqueKeyCount(columns.table());
		if (strategy.matchesAnyUniqueKey() && keys != 1) {
			throw ImportColumns
					.unsupported(dialect + " " + strategy + " matches any of the " + keys + " primary/unique keys of "
							+ state.table + ", not only " + columns.matchKey() + "; use a staging table");
		}
		if (strategy == NativeUpsertStrategy.INSERT_ON_CONFLICT) {
			if (columns.matchConstraint() == null || columns.matchConstraint().getName() == null) {
				throw ImportColumns.unsupported(
						"INSERT ON CONFLICT needs a named constraint on " + columns.matchKey() + " in the Schema");
			}
			if (!columns.insertOnly().isEmpty()) {
				throw ImportColumns.unsupported("The UPSERT of " + dialect + " cannot keep " + columns.insertOnly()
						+ " unchanged in existing rows; use a staging table or ignore the columns");
			}
			if (columns.updates().isEmpty()) {
				throw ImportColumns
						.unsupported("The UPSERT of " + dialect + " needs a column to update; use a staging table");
			}
		}
		refuseIdentitySetting();
		state.diagnostics.add("Native UPSERT " + strategy);
	}

	private void refuseIdentitySetting() {
		if (columns.writesIdentity() && dialect.requiresSessionSettingForExplicitIdentityValues()) {
			throw ImportColumns.unsupported(
					dialect + " needs a session setting for identity values, which JDBC batches do not change");
		}
	}

	private BulkUpsertOption upsertOption() {
		return BulkUpsertOption.builder().keyColumns(columns.matchKey()).updateColumns(columns.updates())
				// No update columns would mean all of them.
				.updateWhenMatched(!columns.updates().isEmpty())
				.insertWhenNotMatched(operation == ImportOperation.MERGE).useTransaction(false)
				.bulkOption(com.sqlapp.jdbc.bulk.BulkOption.builder().keepIdentity(columns.writesIdentity())
						.keepNulls(true).build())
				.build();
	}

	// ---- execution
	// -------------------------------------------------------------------------

	ImportResult run() {
		prepare(true);
		final ImportReport report = check();
		if (!report.isValid()) {
			throw client.exceptionTranslator().apply(new ImportValidationException(report));
		}
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = client.connectionProvider().acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw client.exceptionTranslator()
					.apply(e instanceof final SqlappJdbcException known ? known
							: new ImportException("Cannot acquire a connection for the import: " + e.getMessage(),
									ImportException.Reason.EXECUTION_FAILED, null, e));
		}
		return new Execution(lease).run();
	}

	/** The import on one connection, after a successful validation. */
	private final class Execution {
		private final ConnectionProvider.ConnectionLease lease;
		private final Connection connection;
		private final boolean owns;
		private final ImportRows rows = new ImportRows(ImportRunner.this::open, columns, fingerprint, file);
		private Phase phase = Phase.STAGING;
		private StagedBulkUpsert staged;
		private ImportException.Reason reason = ImportException.Reason.EXECUTION_FAILED;
		/** The connection must not be used or returned to a pool. */
		private boolean unusable;

		private Execution(final ConnectionProvider.ConnectionLease lease) {
			this.lease = lease;
			this.connection = lease.connection();
			this.owns = lease.ownsTransaction();
		}

		private ImportResult run() {
			boolean restoreAutoCommit = false;
			Throwable failure = null;
			try {
				if (owns && connection.getAutoCommit()) {
					connection.setAutoCommit(false);
					restoreAutoCommit = true;
				}
				if (state.route == ImportRoute.STAGING) {
					throughStaging();
				} else {
					phase = Phase.TARGET;
					state.affectedRows = direct();
					commitTarget();
				}
			} catch (final SQLException | RuntimeException | Error e) {
				failure = failed(e);
			}
			SqlappJdbcClient.reportFailure(lease, failure, false);
			final Throwable cleanup = SqlappJdbcClient.endLease(lease, restoreAutoCommit, unusable);
			if (failure != null) {
				throw client.thrown(failure, cleanup);
			}
			if (cleanup != null) {
				throw client.exceptionTranslator()
						.apply(new ImportException(
								"The import ended with transaction outcome " + state.outcome
										+ ", but cleaning up the connection failed: " + cleanup,
								ImportException.Reason.CLEANUP_FAILED, state.result(), cleanup));
			}
			return state.result();
		}

		private Long direct() throws SQLException {
			final Table table = rows.table();
			if (operation == ImportOperation.INSERT) {
				return insert.execute(connection, table, insert.insertOptions(columns.writesIdentity()));
			}
			return state.route == ImportRoute.BULK_UPSERT ? (Long) upsert.execute(connection, table, upsertOption())
					: new ImportBatch(dialect, columns, operation).execute(connection, table);
		}

		private void throughStaging() throws SQLException {
			final StagingBulkUpsertExecutor executor = (StagingBulkUpsertExecutor) upsert;
			final String existing = settings.stagingTable();
			staged = existing == null ? executor.stage(connection, rows.table(), upsertOption())
					: executor.stageInto(connection, rows.table(), upsertOption(), existing);
			state.stagingTable = staged.stagingTable();
			staged.create();
			state.stagingTableRemains = true;
			// The staging table must survive a rollback of the target transaction.
			commitStaging();
			final Integer commitRows = settings.stagingCommitRows() == null
					? Integer.valueOf(FileImport.DEFAULT_STAGING_COMMIT_ROWS)
					: settings.stagingCommitRows();
			final StagedBulkUpsert.Load load = staged.load(owns ? commitRows : null);
			state.directLoad = load.direct();
			state.stagingCommits = load.commits();
			commitStaging();
			final long count = staged.count();
			if (count != state.readRows) {
				throw new SQLException("The staging table " + staged.stagingTable() + " has " + count
						+ " rows after loading " + state.readRows
						+ " records; a temporary table that loses its rows at a commit cannot be used here");
			}
			if (staged.hasDuplicateKeys()) {
				reason = ImportException.Reason.DUPLICATE_KEY;
				throw new SQLException("The database treats the keys " + columns.matchKey()
						+ " of several records as equal, for example because of its collation");
			}
			state.keyCollationChecked = true;
			commitStaging();
			phase = Phase.TARGET;
			state.affectedRows = staged.apply();
			if (staged.isExisting()) {
				staged.clear();
			}
			commitTarget();
			if (staged.isExisting()) {
				state.stagingTableRemains = false;
			} else {
				dropStaging();
			}
		}

		private void commitStaging() throws SQLException {
			if (owns) {
				connection.commit();
			}
		}

		private void commitTarget() throws SQLException {
			if (owns) {
				phase = Phase.COMMIT;
				connection.commit();
				phase = Phase.CLEANUP;
				state.outcome = TransactionOutcome.COMMITTED;
			} else {
				state.outcome = TransactionOutcome.PENDING;
			}
		}

		private void dropStaging() throws SQLException {
			staged.drop();
			commitStaging();
			state.stagingTableRemains = false;
		}

		/** Ends the transaction, cleans up what is safe and describes the failure. */
		private Throwable failed(final Throwable e) {
			final String detail;
			if (!owns) {
				state.outcome = TransactionOutcome.PENDING;
				detail = "; the caller must roll back its transaction";
			} else if (phase == Phase.COMMIT) {
				unusable = true;
				state.outcome = TransactionOutcome.UNKNOWN;
				reason = ImportException.Reason.COMMIT_FAILED;
				detail = "; the commit failed, so it is unknown whether " + state.table
						+ " was changed. Check it before importing again";
			} else if (phase == Phase.CLEANUP) {
				unusable = true;
				reason = ImportException.Reason.CLEANUP_FAILED;
				detail = "; the import is committed, only its cleanup failed";
			} else {
				final boolean confirmed = SqlappJdbcClient.rollback(lease, e) == TransactionOutcome.ROLLED_BACK;
				unusable = !confirmed;
				state.outcome = phase == Phase.STAGING ? TransactionOutcome.NOT_REQUIRED
						: confirmed ? TransactionOutcome.ROLLED_BACK : TransactionOutcome.UNKNOWN;
				detail = state.outcome == TransactionOutcome.UNKNOWN
						? "; the rollback failed, so check " + state.table + " before importing again"
						: "; " + state.table + " was not changed";
				if (confirmed && state.stagingTableRemains) {
					discardStaging(e);
				}
			}
			if (e instanceof Error) {
				return e;
			}
			final ImportRows.ReadException reading = rows.failure();
			if (reading != null) {
				reason = reading.changed() ? ImportException.Reason.FILE_CHANGED : ImportException.Reason.FILE;
			}
			final String remaining = state.stagingTableRemains
					? "; the staging table " + state.stagingTable + " may still exist or have rows"
					: "";
			return new ImportException((reading != null ? reading.getMessage() : message(e)) + detail + remaining, reason,
					state.result(), e);
		}

		/** The failure of a batch names its reason only in the next exception. */
		private static String message(final Throwable failure) {
			for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
				if (cause instanceof final SQLException sql && sql.getNextException() != null
						&& !String.valueOf(failure.getMessage()).contains(String.valueOf(sql.getNextException().getMessage()))) {
					return failure.getMessage() + ": " + sql.getNextException().getMessage();
				}
			}
			return failure.getMessage();
		}

		/** After a confirmed rollback of an owned connection. */
		private void discardStaging(final Throwable failure) {
			try {
				if (staged.isExisting()) {
					staged.clear();
					connection.commit();
					state.stagingTableRemains = false;
				} else {
					dropStaging();
				}
			} catch (final SQLException | RuntimeException e) {
				failure.addSuppressed(e);
				unusable = true;
			}
		}
	}
}
