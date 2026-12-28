/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.StagedBulkUpsert;
import dev.sqlapp.jdbc.bulk.StagingBulkUpsertExecutor;

/**
 * Shared route, staging and transaction coordinator; source validation stays in
 * adapters.
 */
final class BulkExecution {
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
	private final InputSettings settings;
	private final ImportOperation operation;
	private final ImportColumns columns;
	private final ImportResult.State state;
	private final Dialect dialect;
	private BulkInsertExecutor insert;
	private BulkUpsertExecutor upsert;
	private boolean plannedOwned;
	private boolean timed;

	BulkExecution(SqlappJdbcClient client, InputSettings settings, ImportOperation operation, ImportColumns columns,
			ImportResult.State state, Dialect dialect) {
		this.client = client;
		this.settings = settings;
		this.operation = operation;
		this.columns = columns;
		this.state = state;
		this.dialect = dialect;
	}

	/** Selects the route or refuses the import. */
	void selectRoute(final Connection connection, final boolean owns) throws SQLException {
		selectRoute(connection, owns, false);
	}

	void selectRoute(final Connection connection, final boolean owns, final boolean variableColumns)
			throws SQLException {
		selectRoute(connection, owns, variableColumns, false);
	}

	void selectRoute(final Connection connection, final boolean owns, final boolean variableColumns,
			final boolean forceStaging) throws SQLException {
		plannedOwned = owns;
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
		timed = StatementTimeout.isLimited(connection);
		if (timed) {
			insert = BulkInsertResolver.resolve(dialect, BulkInsertMethod.JDBC_BATCH);
			state.diagnostics.add("Statement timeout uses JDBC batches instead of native bulk transfer");
		}
		final boolean required = forceStaging || settings.staging() == StagingMode.REQUIRED
				|| settings.stagingTable() != null;
		if (variableColumns) {
			if (required || settings.stagingCommitRows() != null) {
				throw ImportColumns.unsupported(
						"JSONL/YAML preserve per-record omissions with JDBC batches; staging settings are unsupported");
			}
			state.route = ImportRoute.JDBC_BATCH;
			state.diagnostics.add("Per-record column presence uses JDBC batches in input order");
			return;
		}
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
		if (!timed) {
			state.diagnostics.add(dialect + " has no bulk insert provider");
		}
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
		checkNativeUpsert(columns, false);
	}

	private void checkNativeUpsert(final ImportColumns columns, final boolean variableColumns) {
		final NativeUpsertStrategy strategy = dialect.getNativeUpsertStrategy();
		if (strategy == null) {
			throw ImportColumns.unsupported(dialect + " has no verified native UPSERT to merge with");
		}
		final int keys = EntityWriter.uniqueKeyCount(columns.table());
		if (strategy.matchesAnyUniqueKey() && keys != 1) {
			throw ImportColumns.unsupported(dialect + " " + strategy + " matches any of the " + keys
					+ " primary/unique keys of " + state.table + ", not only " + columns.matchKey()
					+ (variableColumns ? "; JSONL/YAML JDBC merges cannot safely use this strategy"
							: "; use a staging table"));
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
			if (!variableColumns && columns.updates().isEmpty()) {
				throw ImportColumns
						.unsupported("The UPSERT of " + dialect + " needs a column to update; use a staging table");
			}
		} else if (strategy == NativeUpsertStrategy.INSERT_OR_UPDATE) {
			if (columns.matchConstraint() == null || !columns.matchConstraint().isPrimaryKey()) {
				throw ImportColumns.unsupported(
						"INSERT OR UPDATE of " + dialect + " matches the primary key only, not " + columns.matchKey());
			}
			if (!columns.insertOnly().isEmpty()) {
				throw ImportColumns.unsupported("INSERT OR UPDATE of " + dialect + " cannot keep "
						+ columns.insertOnly() + " unchanged in existing rows");
			}
		}
		refuseIdentitySetting(columns);
		final String diagnostic = "Native UPSERT " + strategy;
		if (!state.diagnostics.contains(diagnostic))
			state.diagnostics.add(diagnostic);
	}

	/**
	 * The same batch safety checks apply to every column shape, before any target
	 * write.
	 */
	void verifyVariableColumns(final ImportColumns columns) {
		if (operation == ImportOperation.MERGE)
			checkNativeUpsert(columns, true);
		else
			refuseIdentitySetting(columns);
	}

	private void refuseIdentitySetting() {
		refuseIdentitySetting(columns);
	}

	private void refuseIdentitySetting(final ImportColumns columns) {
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
				.bulkOption(dev.sqlapp.jdbc.bulk.BulkOption.builder().keepIdentity(columns.writesIdentity())
						.insertMethod(timed ? BulkInsertMethod.JDBC_BATCH : BulkInsertMethod.AUTO).keepNulls(true)
						.build())
				.build();
	}

	ImportResult run(final RowInput rows) {
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = client.connectionProvider().acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw client.exceptionTranslator()
					.apply(e instanceof final SqlappJdbcException known ? known
							: new ImportException("Cannot acquire a connection for the import: " + e.getMessage(),
									ImportException.Reason.EXECUTION_FAILED, null, e));
		}
		return new Execution(lease, rows).run();
	}

	<R> R runStaged(final RowInput rows, final Function<? super StagedImport, ? extends R> work) {
		final ConnectionProvider.ConnectionLease lease;
		try {
			lease = client.connectionProvider().acquireForWrite();
		} catch (final SQLException | RuntimeException e) {
			throw client.exceptionTranslator()
					.apply(e instanceof final SqlappJdbcException known ? known
							: new ImportException("Cannot acquire a connection for the import: " + e.getMessage(),
									ImportException.Reason.EXECUTION_FAILED, null, e));
		}
		return new Execution(lease, rows).runStaged(work);
	}

	/** Shared execution; each adapter establishes its own validation timing. */
	private final class Execution {
		private final ConnectionProvider.ConnectionLease lease;
		private final Connection connection;
		private final boolean owns;
		private final RowInput rows;
		private Phase phase = Phase.STAGING;
		private StagedBulkUpsert staged;
		private ImportException.Reason reason = ImportException.Reason.EXECUTION_FAILED;
		/** The connection must not be used or returned to a pool. */
		private boolean unusable;

		private Execution(final ConnectionProvider.ConnectionLease lease, final RowInput rows) {
			this.rows = rows;
			this.lease = lease;
			this.connection = lease.connection();
			this.owns = lease.ownsTransaction();
		}

		private ImportResult run() {
			boolean restoreAutoCommit = false;
			Throwable failure = null;
			try {
				if (owns != plannedOwned || !owns && connection.getAutoCommit()) {
					reason = ImportException.Reason.TRANSACTION_REQUIRED;
					throw new SQLException(
							"Transaction ownership changed during preparation, or the borrowed execution connection has auto-commit enabled");
				}
				if (owns && connection.getAutoCommit()) {
					connection.setAutoCommit(false);
					restoreAutoCommit = true;
				}
				if (state.route == ImportRoute.STAGING) {
					throughStaging();
				} else {
					phase = Phase.TARGET;
					state.affectedRows = direct();
					rows.complete();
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
				final ImportException cleanupFailure = new ImportException(
						"The import ended with transaction outcome " + state.outcome
								+ ", but cleaning up the connection failed: " + cleanup,
						ImportException.Reason.CLEANUP_FAILED, state.result(), cleanup);
				cleanupFailure.bindTransaction(lease);
				throw client.exceptionTranslator().apply(cleanupFailure);
			}
			return state.result();
		}

		private Long direct() throws SQLException {
			if (rows.hasVariableColumns())
				return rows.executeBatches(connection);
			final Table table = rows.table();
			if (operation == ImportOperation.INSERT) {
				return insert.execute(connection, table, insert.insertOptions(columns.writesIdentity()));
			}
			return state.route == ImportRoute.BULK_UPSERT ? (Long) upsert.execute(connection, table, upsertOption())
					: new ImportBatch(dialect, columns, operation).execute(connection, table);
		}

		private void throughStaging() throws SQLException {
			stageAndLoad();
			applyStaged();
		}

		private void stageAndLoad() throws SQLException {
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
			rows.complete();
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
		}

		private void applyStaged() throws SQLException {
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

		private <R> R runStaged(final Function<? super StagedImport, ? extends R> work) {
			boolean restoreAutoCommit = false;
			Throwable failure = null;
			boolean callbackFailure = false;
			boolean applied = false;
			R value = null;
			try {
				if (owns != plannedOwned || !owns && connection.getAutoCommit()) {
					reason = ImportException.Reason.TRANSACTION_REQUIRED;
					throw new SQLException(
							"Transaction ownership changed during preparation, or the borrowed execution connection has auto-commit enabled");
				}
				if (owns && connection.getAutoCommit()) {
					connection.setAutoCommit(false);
					restoreAutoCommit = true;
				}
				stageAndLoad();
				final String targetSql = dialect.getObjectFullName(columns.table().getCatalogName(),
						columns.table().getSchemaName(), columns.table().getName());
				final TransactionScope scope = new TransactionScope(connection);
				final SqlappJdbcClient scopedClient = client.scopedClient(scope);
				final boolean[] active = { true };
				final boolean[] appliedFlag = { false };
				final StagedImport handle = new StagedImport() {
					private void requireActive() {
						if (!active[0]) {
							throw new IllegalStateException(appliedFlag[0]
									? "The staged import has already been applied"
									: "The staged import is no longer active");
						}
					}

					@Override
					public String stagingTable() {
						return staged.stagingTable();
					}

					@Override
					public String targetTable() {
						return targetSql;
					}

					@Override
					public ImportOperation operation() {
						return operation;
					}

					@Override
					public List<String> matchKey() {
						return List.copyOf(columns.matchKey());
					}

					@Override
					public List<String> writtenColumns() {
						return List.copyOf(columns.written());
					}

					@Override
					public List<String> updateColumns() {
						return List.copyOf(columns.updates());
					}

					@Override
					public long stagedRowCount() {
						requireActive();
						try {
							return staged.count();
						} catch (final SQLException e) {
							throw new ImportException("Failed to count staged rows: " + e.getMessage(),
									ImportException.Reason.EXECUTION_FAILED, state.result(), e);
						}
					}

					@Override
					public SqlappJdbcClient client() {
						requireActive();
						return scopedClient;
					}

					@Override
					public StagedImportDiff previewDiff() {
						requireActive();
						try {
							if (staged.hasDuplicateKeys()) {
								reason = ImportException.Reason.DUPLICATE_KEY;
								throw new ImportException(
										"The database treats the keys " + columns.matchKey()
												+ " of several staged records as equal",
										ImportException.Reason.DUPLICATE_KEY, state.result(), null);
							}
							return computeDiff(targetSql, staged.stagingTable());
						} catch (final SQLException e) {
							throw new ImportException("Failed to preview staged differences: " + e.getMessage(),
									ImportException.Reason.EXECUTION_FAILED, state.result(), e);
						}
					}

					@Override
					public ImportResult apply() {
						requireActive();
						try {
							if (staged.hasDuplicateKeys()) {
								reason = ImportException.Reason.DUPLICATE_KEY;
								throw new SQLException("The database treats the keys " + columns.matchKey()
										+ " of several staged records as equal");
							}
							scope.close();
							active[0] = false;
							appliedFlag[0] = true;
							applyStaged();
							return state.result();
						} catch (final SQLException e) {
							throw new ApplySqlFailure(e);
						}
					}
				};
				try {
					value = work.apply(handle);
					applied = appliedFlag[0];
				} catch (final ApplySqlFailure e) {
					throw e.sql;
				} catch (final RuntimeException | Error e) {
					applied = appliedFlag[0];
					callbackFailure = !(e instanceof ImportException);
					throw e;
				} finally {
					active[0] = false;
					scope.close();
				}
				if (!applied) {
					state.outcome = TransactionOutcome.NOT_REQUIRED;
					if (owns) {
						connection.rollback();
						discardStaging(null);
					} else if (state.stagingTableRemains) {
						if (staged.isExisting()) {
							staged.clear();
						} else {
							staged.drop();
						}
						state.stagingTableRemains = false;
					}
				}
			} catch (final SQLException | RuntimeException | Error e) {
				if (callbackFailure) {
					cleanupAfterCallbackFailure(e);
					failure = e;
				} else {
					failure = failed(e);
				}
			}
			SqlappJdbcClient.reportFailure(lease, failure, false);
			final Throwable cleanup = SqlappJdbcClient.endLease(lease, restoreAutoCommit, unusable);
			if (failure != null) {
				if (callbackFailure) {
					if (cleanup != null) {
						failure.addSuppressed(cleanup);
					}
					if (failure instanceof final RuntimeException runtime) {
						throw runtime;
					}
					throw (Error) failure;
				}
				throw client.thrown(failure, cleanup);
			}
			if (cleanup != null) {
				final ImportException cleanupFailure = new ImportException(
						"The staged import ended with transaction outcome " + state.outcome
								+ ", but cleaning up the connection failed: " + cleanup,
						ImportException.Reason.CLEANUP_FAILED, state.result(), cleanup);
				cleanupFailure.bindTransaction(lease);
				throw client.exceptionTranslator().apply(cleanupFailure);
			}
			return value;
		}

		private StagedImportDiff computeDiff(final String targetSql, final String stagingSql) throws SQLException {
			final List<String> keys = columns.matchKey();
			final List<String> updates = columns.updates();
			final String joinOn = keys.stream()
					.map(k -> "t." + dialect.quote(k) + " = s." + dialect.quote(k))
					.collect(Collectors.joining(" AND "));
			final String matchedCheck = "t." + dialect.quote(keys.get(0)) + " IS NOT NULL";
			final String updatedExpr;
			if (updates.isEmpty()) {
				updatedExpr = "0";
			} else {
				final String anyDiff = updates.stream().map(c -> {
					final String q = dialect.quote(c);
					return "(t." + q + " <> s." + q + " OR (t." + q + " IS NULL AND s." + q + " IS NOT NULL) OR (t."
							+ q + " IS NOT NULL AND s." + q + " IS NULL))";
				}).collect(Collectors.joining(" OR "));
				updatedExpr = "COALESCE(SUM(CASE WHEN " + matchedCheck + " AND (" + anyDiff + ") THEN 1 ELSE 0 END), 0)";
			}
			final String sql = "SELECT COUNT(*), COALESCE(SUM(CASE WHEN " + matchedCheck + " THEN 1 ELSE 0 END), 0), "
					+ updatedExpr + " FROM " + stagingSql + " s LEFT JOIN " + targetSql + " t ON " + joinOn;
			try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
				rs.next();
				final long stagedRows = rs.getLong(1);
				final long matchedRows = rs.getLong(2);
				final long updatedRows = rs.getLong(3);
				final long unmatchedRows = stagedRows - matchedRows;
				final long insertedRows = operation == ImportOperation.MERGE ? unmatchedRows : 0L;
				final long unchangedRows = matchedRows - updatedRows;
				return new StagedImportDiff(operation, state.table, stagingSql, stagedRows, matchedRows, insertedRows,
						updatedRows, unchangedRows, unmatchedRows);
			}
		}

		private void cleanupAfterCallbackFailure(final Throwable e) {
			if (!owns) {
				if (state.stagingTableRemains) {
					try {
						if (staged.isExisting()) {
							staged.clear();
						} else {
							staged.drop();
						}
						state.stagingTableRemains = false;
					} catch (final SQLException | RuntimeException cleanupError) {
						e.addSuppressed(cleanupError);
					}
				}
				return;
			}
			final boolean confirmed = SqlappJdbcClient.rollback(lease, e) == TransactionOutcome.ROLLED_BACK;
			unusable = !confirmed;
			if (confirmed && state.stagingTableRemains) {
				discardStaging(e);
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
				state.outcome = reason == ImportException.Reason.TRANSACTION_REQUIRED ? TransactionOutcome.NOT_REQUIRED
						: TransactionOutcome.PENDING;
				detail = state.outcome == TransactionOutcome.NOT_REQUIRED ? "; the target was not changed" : "";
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
			final RuntimeException reading = rows.failure(e);
			if (reading != null) {
				reason = rows.failureReason();
			}
			final String remaining = state.stagingTableRemains
					? "; the staging table " + state.stagingTable + " may still exist or have rows"
					: "";
			return rows.exception((reading != null ? reading.getMessage() : message(e)) + detail + remaining, reason,
					state.result(), e);
		}

		/** The failure of a batch names its reason only in the next exception. */
		private static String message(final Throwable failure) {
			for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
				if (cause instanceof final SQLException sql && sql.getNextException() != null && !String
						.valueOf(failure.getMessage()).contains(String.valueOf(sql.getNextException().getMessage()))) {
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
				if (failure != null) {
					failure.addSuppressed(e);
				}
				unusable = true;
			}
		}
	}

	private static final class ApplySqlFailure extends RuntimeException {
		private static final long serialVersionUID = 1L;
		final SQLException sql;

		ApplySqlFailure(final SQLException sql) {
			super(sql);
			this.sql = sql;
		}
	}
}
