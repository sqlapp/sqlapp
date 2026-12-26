/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.OptionalLong;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.iterator.IteratorCloseUtils;

/** Shared phases of the bulk upserts that go through a staging table. */
public abstract class AbstractStagingBulkUpsertExecutor implements StagingBulkUpsertExecutor {
	protected final Dialect dialect;

	protected AbstractStagingBulkUpsertExecutor(final Dialect dialect) {
		this.dialect = java.util.Objects.requireNonNull(dialect, "dialect");
	}

	/** Validated name of the staging table to create. */
	protected abstract String stagingName(BulkUpsertOption option);

	protected abstract String createStagingSql(String staging, String target, List<Column> columns,
			BulkUpsertOption option);

	/**
	 * Creates the staging table. Override this when the statement needs catalog
	 * information from the connection; the default writes
	 * {@link #createStagingSql(String, String, List, BulkUpsertOption)}.
	 *
	 * @param connection connection
	 * @param table      target model
	 * @param staging    staging table name as SQL
	 * @param target     target table name as SQL
	 * @param columns    staged columns
	 * @param option     upsert option
	 * @return the CREATE statement
	 * @throws SQLException when the catalog cannot be read
	 */
	protected String createStagingSql(final Connection connection, final Table table, final String staging,
			final String target, final List<Column> columns, final BulkUpsertOption option) throws SQLException {
		return createStagingSql(staging, target, columns, option);
	}

	/** Options for loading the staging table. */
	protected abstract BulkOption stagingBulkOption(BulkOption source);

	protected abstract long apply(Connection connection, Table table, String target, String staging,
			BulkUpsertPlan plan) throws SQLException;

	protected List<String> dropStagingSql(final String staging) {
		return List.of("DROP TABLE " + staging);
	}

	/** The created staging table as it is written in SQL. */
	protected String stagingSql(final String name) {
		return dialect.quote(name);
	}

	/** The created staging table as input of the bulk insert. */
	protected Table stagingTable(final BulkUpsertPlan plan, final String name) {
		return plan.createStagingTable(name);
	}

	protected String targetName(final Table table) {
		return dialect.getObjectFullName(table.getCatalogName(), table.getSchemaName(), table.getName());
	}

	/** Whether {@link #execute} may own a transaction. */
	protected boolean managesTransaction(final BulkUpsertOption option) {
		return option.isUseTransaction();
	}

	protected boolean supportsExistingStagingTable() {
		return false;
	}

	/**
	 * Fails unless both names are confirmed to be different ordinary tables that
	 * share no rows. The rows of the staging table are deleted at the end, so a
	 * synonym, a view or a partition of the target must not pass. The database has
	 * to resolve the names, because they depend on the session. Required for
	 * executors that support an existing staging table.
	 *
	 * @param target  the target as it is written in SQL
	 * @param staging the existing staging table as it is written in SQL
	 */
	protected void verifyExistingStaging(final Connection connection, final String target, final String staging)
			throws SQLException {
		throw new UnsupportedOperationException(
				dialect.getProductName() + " cannot confirm that " + staging + " is not the target " + target);
	}

	/**
	 * Loads with the direct load of the database. Empty when it cannot be used;
	 * then nothing was written and the rows can be read again.
	 */
	protected OptionalLong loadDirect(final Connection connection, final Table staging, final BulkOption option)
			throws SQLException {
		return OptionalLong.empty();
	}

	@Override
	public long execute(final Connection connection, final Table table, final BulkUpsertOption options)
			throws SQLException {
		final Phases phases = new Phases(connection, table, options, null);
		try (var scope = BulkUpsertExecutionScope.begin(connection, managesTransaction(phases.plan.getOption()))) {
			try {
				phases.create();
				dropStagingSql(phases.stagingSql).forEach(scope::addCleanupSql);
				BulkInsertResolver.resolve(dialect, phases.insertMethod()).execute(connection, phases.staging,
						phases.bulkOption());
				final long affected = phases.apply();
				scope.commit();
				return affected;
			} catch (SQLException | RuntimeException e) {
				scope.rollback(e);
				throw e;
			}
		}
	}

	@Override
	public StagedBulkUpsert stage(final Connection connection, final Table table, final BulkUpsertOption options) {
		return new Phases(connection, table, options, null);
	}

	@Override
	public StagedBulkUpsert stageInto(final Connection connection, final Table table, final BulkUpsertOption options,
			final String stagingTable) {
		java.util.Objects.requireNonNull(stagingTable, "stagingTable");
		if (!supportsExistingStagingTable()) {
			throw new UnsupportedOperationException(
					dialect.getProductName() + " bulk upsert does not support a staging table created beforehand");
		}
		return new Phases(connection, table, options, stagingTable);
	}

	private final class Phases implements StagedBulkUpsert {
		private final Connection connection;
		private final Table table;
		private final BulkUpsertPlan plan;
		private final Table staging;
		private final String stagingSql;
		private final String target;
		private final boolean existing;

		private Phases(final Connection connection, final Table table, final BulkUpsertOption options,
				final String existingTable) {
			this.connection = java.util.Objects.requireNonNull(connection, "connection");
			this.table = java.util.Objects.requireNonNull(table, "table");
			this.plan = BulkUpsertPlan.resolve(table, options);
			this.existing = existingTable != null;
			if (existing) {
				final String[] names = existingTable.split("\\.", -1);
				if (names.length > 2 || java.util.Arrays.stream(names).anyMatch(String::isBlank)) {
					throw new IllegalArgumentException(
							"Name the staging table as table or schema.table: " + existingTable);
				}
				final String schema = names.length == 2 ? names[0] : null;
				final String name = names[names.length - 1];
				this.staging = plan.createStagingTable(name);
				this.staging.setSchemaName(schema);
				this.stagingSql = (schema == null ? "" : dialect.quote(schema) + ".") + dialect.quote(name);
			} else {
				final String name = stagingName(plan.getOption());
				this.staging = AbstractStagingBulkUpsertExecutor.this.stagingTable(plan, name);
				this.stagingSql = stagingSql(name);
			}
			this.target = targetName(table);
		}

		private BulkOption bulkOption() {
			return stagingBulkOption(plan.getOption().getBulkOption());
		}

		private BulkInsertMethod insertMethod() {
			final BulkOption source = plan.getOption().getBulkOption();
			return source == null ? BulkInsertMethod.AUTO : source.getInsertMethod();
		}

		@Override
		public String stagingTable() {
			return stagingSql;
		}

		@Override
		public boolean isExisting() {
			return existing;
		}

		@Override
		public void create() throws SQLException {
			if (!existing) {
				execute(createStagingSql(connection, table, stagingSql, target, plan.getStagingColumns(),
						plan.getOption()));
				return;
			}
			verifyExistingStaging(connection, target, stagingSql);
			final String sql = "SELECT " + columns(plan.getStagingColumns()) + " FROM " + stagingSql;
			try (Statement statement = connection.createStatement()) {
				statement.setMaxRows(1);
				try (var result = statement.executeQuery(sql)) {
					if (result.next()) {
						throw new SQLException("The staging table " + stagingSql + " is not empty");
					}
				}
			}
		}

		@Override
		public Load load(final Integer commitRows) throws SQLException {
			if (commitRows != null && commitRows <= 0) {
				throw new IllegalArgumentException("commitRows must be greater than zero");
			}
			if (insertMethod() != BulkInsertMethod.JDBC_BATCH
					&& loadDirect(connection, staging, bulkOption()).isPresent()) {
				return new Load(true, 0);
			}
			final BulkInsertExecutor insert = BulkInsertResolver.resolve(dialect, insertMethod());
			if (commitRows == null) {
				insert.execute(connection, staging, bulkOption());
				return new Load(false, 0);
			}
			// One pass over the rows; every execution takes the next part of it.
			final Iterator<Row> rows = staging.getRows().iterator();
			Throwable failure = null;
			long commits = 0;
			try {
				staging.setRowIteratorHandler(collection -> new Part(rows, commitRows));
				while (rows.hasNext()) {
					insert.execute(connection, staging, bulkOption());
					connection.commit();
					commits++;
				}
				return new Load(false, commits);
			} catch (SQLException | RuntimeException | Error e) {
				failure = e;
				throw e;
			} finally {
				IteratorCloseUtils.close(failure, rows);
			}
		}

		@Override
		public long count() throws SQLException {
			try (Statement statement = connection.createStatement();
					var result = statement.executeQuery("SELECT COUNT(*) FROM " + stagingSql)) {
				result.next();
				return result.getLong(1);
			}
		}

		@Override
		public boolean hasDuplicateKeys() throws SQLException {
			try (Statement statement = connection.createStatement()) {
				statement.setMaxRows(1);
				try (var result = statement.executeQuery("SELECT COUNT(*) FROM " + stagingSql + " GROUP BY "
						+ columns(plan.getKeyColumns()) + " HAVING COUNT(*) > 1")) {
					return result.next();
				}
			}
		}

		@Override
		public long apply() throws SQLException {
			return AbstractStagingBulkUpsertExecutor.this.apply(connection, table, target, stagingSql, plan);
		}

		@Override
		public void clear() throws SQLException {
			execute("DELETE FROM " + stagingSql);
		}

		@Override
		public void drop() throws SQLException {
			if (!existing) {
				for (final String sql : dropStagingSql(stagingSql)) {
					execute(sql);
				}
			}
		}

		private void execute(final String sql) throws SQLException {
			try (Statement statement = connection.createStatement()) {
				statement.execute(sql);
			}
		}

		private String columns(final List<Column> columns) {
			return columns.stream().map(column -> dialect.quote(column.getName()))
					.collect(java.util.stream.Collectors.joining(", "));
		}
	}

	/** The next rows of a shared iterator, which stays open. */
	private static final class Part implements Iterator<Row> {
		private final Iterator<Row> rows;
		private int remaining;

		private Part(final Iterator<Row> rows, final int size) {
			this.rows = rows;
			this.remaining = size;
		}

		@Override
		public boolean hasNext() {
			return remaining > 0 && rows.hasNext();
		}

		@Override
		public Row next() {
			if (!hasNext()) {
				throw new NoSuchElementException();
			}
			remaining--;
			return rows.next();
		}
	}
}
