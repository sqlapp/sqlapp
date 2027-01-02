/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.IdentityGenerationType;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.dbtest.TableRows.DataRow;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;

/** Deletes and inserts the rows of a data set in one transaction. */
final class DataSetLoader {
	private static final Logger logger = LogManager.getLogger(DataSetLoader.class);

	private final ConnectionSource.Scope scope;
	private final Connection connection;
	private final boolean owned;
	private final Dialect dialect;
	private final LoadOptions options;
	private final MetadataCache metadata;
	/** Counters that were raised on a separate connection before the rows were loaded. */
	private final Map<Column, GeneratedKeyCounters.Result> raisedAhead = new IdentityHashMap<>();
	private String separateFailure = "";

	DataSetLoader(final ConnectionSource.Scope scope, final Dialect dialect, final LoadOptions options,
			final MetadataCache metadata) {
		this.scope = scope;
		this.metadata = metadata;
		this.connection = scope.connection();
		this.owned = scope.owned();
		this.dialect = dialect;
		this.options = options;
	}

	/** One INSERT statement: consecutive rows that name the same columns. */
	private record Group(Table table, List<DataRow> source, boolean identity) {
	}

	LoadResult load(final List<TableRows> source) throws SQLException {
		final List<TableRows> tables = Table.TableOrder.CREATE.sort(source, TableRows::table);
		// Everything that can fail without the database is done before the first change.
		final Map<Table, List<Group>> groups = new IdentityHashMap<>();
		for (final TableRows rows : tables) {
			groups.put(rows.table(), groups(rows));
		}
		if (!owned) {
			return loadBorrowed(tables, groups);
		}
		final boolean autoCommit = connection.getAutoCommit();
		if (autoCommit) {
			connection.setAutoCommit(false);
		}
		try {
			final LoadResult result = execute(tables, groups, connection::rollback);
			connection.commit();
			return result;
		} catch (final SQLException | RuntimeException | Error e) {
			undo(connection::rollback, e);
			throw e;
		} finally {
			if (autoCommit) {
				connection.setAutoCommit(true);
			}
		}
	}

	private LoadResult loadBorrowed(final List<TableRows> tables, final Map<Table, List<Group>> groups)
			throws SQLException {
		raiseCountersAhead(tables, groups);
		scope.flush();
		final Savepoint savepoint = savepoint();
		final Undo undo = savepoint == null ? () -> {
		} : () -> connection.rollback(savepoint);
		try {
			final LoadResult result = execute(tables, groups, undo);
			if (savepoint != null) {
				release(savepoint);
			}
			return result;
		} catch (final SQLException | RuntimeException | Error e) {
			undo(undo, e);
			throw e;
		}
	}

	private interface Undo {
		void run() throws SQLException;
	}

	private static void undo(final Undo undo, final Throwable failure) {
		try {
			undo.run();
		} catch (final SQLException e) {
			failure.addSuppressed(e);
		}
	}

	/** Lets a failed load be undone without touching the changes of the caller. */
	private Savepoint savepoint() throws SQLException {
		if (connection.getAutoCommit() || !connection.getMetaData().supportsSavepoints()) {
			return null;
		}
		return connection.setSavepoint();
	}

	private void release(final Savepoint savepoint) {
		try {
			connection.releaseSavepoint(savepoint);
		} catch (final SQLException e) {
			// SQL Server and Oracle have no release; the savepoint ends with the transaction,
			// or a raised counter has already ended it.
			logger.trace("Savepoint is not released", e);
		}
	}

	private LoadResult execute(final List<TableRows> tables, final Map<Table, List<Group>> groups, final Undo undo)
			throws SQLException {
		final Map<Table, Long> deleted = new IdentityHashMap<>();
		if (options.strategy() == LoadStrategy.CLEAN_INSERT) {
			for (final TableRows rows : tables.reversed()) {
				deleted.put(rows.table(), delete(rows.table(), tables, undo));
			}
		}
		final List<LoadResult.LoadedTable> loaded = new ArrayList<>();
		for (final TableRows rows : tables) {
			for (final Group group : groups.get(rows.table())) {
				insert(group, tables);
			}
			loaded.add(new LoadResult.LoadedTable(rows.table().getSchemaName(), rows.table().getName(),
					deleted.getOrDefault(rows.table(), 0L), rows.rows().size()));
		}
		return new LoadResult(loaded, synchronizeCounters(tables));
	}

	private long delete(final Table table, final List<TableRows> tables, final Undo undo) throws SQLException {
		long count = 0;
		try (Statement statement = connection.createStatement()) {
			for (final SqlOperation operation : dialect.createSqlFactoryRegistry().createSql(table,
					SqlType.DELETE_ALL)) {
				count += Math.max(0, statement.executeUpdate(operation.getSqlText()));
			}
			return count;
		} catch (final SQLException e) {
			final StringBuilder message = new StringBuilder("Cannot delete the rows of ")
					.append(TableRows.displayName(table)).append(": ").append(e.getMessage());
			try {
				// A failed statement can block the transaction, so undo it before reading metadata.
				undo.run();
				final List<String> references = references(table, tables);
				if (!references.isEmpty()) {
					message.append("\nThese tables refer to it and are not in the data set: ")
							.append(String.join(", ", references))
							.append(". If their rows may be deleted too, add them, for example as\n").append(references.getFirst())
							.append(": []");
				}
			} catch (final SQLException | RuntimeException lookup) {
				e.addSuppressed(lookup);
			}
			appendCycle(message, tables);
			throw new DbTestException(message.toString(), e);
		}
	}

	/** Tables outside the data set with a foreign key to the table. Read only after a failure. */
	private List<String> references(final Table table, final List<TableRows> tables) throws SQLException {
		final Set<String> known = new HashSet<>();
		tables.forEach(rows -> known.add(TableRows.displayName(rows.table())));
		final Set<String> references = new LinkedHashSet<>();
		readReferences(table.getCatalogName(), table.getSchemaName(), table.getName(), references);
		if (references.isEmpty() && table.getSchemaName() != null) {
			// MySQL drivers call a schema a catalog.
			readReferences(table.getSchemaName(), null, table.getName(), references);
		}
		references.removeAll(known);
		return List.copyOf(references);
	}

	private void readReferences(final String catalog, final String schema, final String table,
			final Set<String> references) throws SQLException {
		try (ResultSet keys = connection.getMetaData().getExportedKeys(catalog, schema, table)) {
			while (keys.next()) {
				final String owner = keys.getString("FKTABLE_SCHEM") != null ? keys.getString("FKTABLE_SCHEM")
						: keys.getString("FKTABLE_CAT");
				final String name = keys.getString("FKTABLE_NAME");
				references.add(owner == null ? name : owner + "." + name);
			}
		}
	}

	/** The order of tables in a foreign key cycle is arbitrary, so name them. */
	private static void appendCycle(final StringBuilder message, final List<TableRows> tables) {
		final Set<String> cycle = cycle(tables.stream().map(TableRows::table).toList());
		if (!cycle.isEmpty()) {
			message.append("\nThe foreign keys of these tables form a cycle, which has no safe order: ")
					.append(String.join(", ", cycle));
		}
	}

	/** Tables whose parent comes after them in the sorted order, and those parents. */
	static Set<String> cycle(final List<Table> sorted) {
		final Set<String> cycle = new LinkedHashSet<>();
		for (int child = 0; child < sorted.size(); child++) {
			for (final ForeignKeyConstraint key : sorted.get(child).getConstraints().getForeignKeyConstraints()) {
				for (int parent = child + 1; parent < sorted.size(); parent++) {
					if (key.getRelatedTable() != null
							&& SchemaUtils.isSameTable(sorted.get(parent), key.getRelatedTable())) {
						cycle.add(TableRows.displayName(sorted.get(child)));
						cycle.add(TableRows.displayName(sorted.get(parent)));
					}
				}
			}
		}
		return cycle;
	}

	private List<Group> groups(final TableRows rows) {
		final List<Group> groups = new ArrayList<>();
		final Map<String, ColumnValues> converters = new LinkedHashMap<>();
		Set<String> names = null;
		Group group = null;
		for (final DataRow source : rows.rows()) {
			if (source.values().isEmpty()) {
				throw new DataSetException(source.location() + " names no column");
			}
			if (!source.values().keySet().equals(names)) {
				names = source.values().keySet();
				group = group(rows.table(), names, source);
				groups.add(group);
			}
			group.source().add(source);
			final Row row = group.table().newRow();
			for (final Column column : group.table().getColumns()) {
				final Object value = source.values().get(column.getName());
				final ColumnValues values = converters.computeIfAbsent(column.getName(),
						name -> new ColumnValues(dialect, rows.table().getColumns().get(name)));
				try {
					row.put(column, values.toLoad(value));
				} catch (final RuntimeException e) {
					throw new DataSetException("Cannot convert " + source.location() + "." + column.getName() + " = "
							+ value + " to " + column.getDataType() + ": " + e.getMessage(), e);
				}
			}
			group.table().getRows().add(row);
		}
		return groups;
	}

	/** The table with only the named columns, so that the others get their defaults. */
	private Group group(final Table table, final Set<String> names, final DataRow first) {
		final Table copy = new Table(table.getName());
		copy.setDialect(dialect);
		copy.setCatalogName(table.getCatalogName());
		copy.setSchemaName(table.getSchemaName());
		boolean identity = false;
		for (final Column column : table.getColumns()) {
			if (!names.contains(column.getName())) {
				continue;
			}
			if (column.isHidden() || column.getFormula() != null && !column.getFormula().isEmpty()) {
				throw new DataSetException(first.location() + ": the database computes the column " + column.getName()
						+ "; leave it out when loading");
			}
			identity |= column.isIdentity();
			copy.getColumns().add(column.clone());
		}
		return new Group(copy, new ArrayList<>(), identity);
	}

	private void insert(final Group group, final List<TableRows> tables) throws SQLException {
		final BulkInsertExecutor executor = BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO);
		try {
			executor.execute(connection, group.table(), executor.insertOptions(group.identity()));
		} catch (final SQLException | RuntimeException e) {
			final DataRow first = group.source().getFirst();
			final StringBuilder message = new StringBuilder("Cannot insert into ")
					.append(TableRows.displayName(group.table())).append(", rows from ").append(first.location());
			if (group.source().size() > 1) {
				message.append(" to ").append(group.source().getLast().location());
			}
			message.append(": ").append(e.getMessage());
			if (group.identity()) {
				for (final Column column : group.table().getColumns()) {
					if (column.isIdentity() && column.getIdentityGenerationType() != IdentityGenerationType.ByDefault) {
						message.append("\nIf the database accepts no value for the identity column ").append(column.getName())
								.append(" because it is GENERATED ALWAYS, leave the column out of the file or declare it"
										+ " GENERATED BY DEFAULT");
					}
				}
			}
			appendCycle(message, tables);
			throw new DbTestException(message.toString(), e);
		}
	}

	/** The identity columns whose values the file gives. */
	private static List<Column> loadedKeys(final TableRows rows) {
		return rows.table().getColumns().stream()
				.filter(column -> column.isIdentity()
						|| column.getDataType() != null && column.getDataType().isAutoIncrementable())
				.filter(column -> rows.rows().stream().anyMatch(row -> row.values().get(column.getName()) != null))
				.toList();
	}

	/**
	 * Raises counters on a separate connection where it would commit the joined
	 * transaction. This comes before any change, because the statement can need a lock
	 * that the changes would hold. Like a used key, a raised counter is not rolled back.
	 */
	private void raiseCountersAhead(final List<TableRows> tables, final Map<Table, List<Group>> groups)
			throws SQLException {
		if (options.syncCounters() == SyncCounters.OFF || scope.participation() == null
				|| metadata.isSingleConnection() || !GeneratedKeyCounters.commitsImplicitly(dialect)) {
			return;
		}
		for (final TableRows rows : tables) {
			for (final Column column : loadedKeys(rows)) {
				final Long next = nextKey(groups.get(rows.table()), column);
				if (next == null || GeneratedKeyCounters.inspect(connection, rows.table(), column, next, false)
						.action() != GeneratedKeyCounters.Action.BEHIND) {
					continue;
				}
				final Connection separate;
				try {
					separate = scope.participation().openSeparate();
				} catch (final SQLException e) {
					metadata.markSingleConnection();
					separateFailure = " No separate connection was available: " + e.getMessage() + ".";
					return;
				}
				try (separate) {
					final GeneratedKeyCounters.Result result = GeneratedKeyCounters.synchronize(separate, rows.table(),
							column, next, false);
					if (!separate.getAutoCommit()) {
						separate.commit();
					}
					raisedAhead.put(column, result);
				} catch (final SQLException | RuntimeException e) {
					// For example a lock that the test already holds. The check after loading reports it.
					separateFailure = " A separate connection could not raise it either: " + e.getMessage() + ".";
				}
			}
		}
	}

	/** The key after the last one of the file, or null when it does not fit. */
	private static Long nextKey(final List<Group> groups, final Column column) {
		final long step = column.getIdentityStep() == null ? 1 : column.getIdentityStep();
		BigDecimal last = null;
		for (final Group group : groups) {
			final Column loaded = group.table().getColumns().get(column.getName());
			if (loaded == null) {
				continue;
			}
			for (final var row : group.table().getRows()) {
				if (row.get(loaded) instanceof final Number number) {
					final BigDecimal key = new BigDecimal(number.toString());
					last = last == null ? key : step < 0 ? last.min(key) : last.max(key);
				}
			}
		}
		try {
			return last == null ? null : last.add(BigDecimal.valueOf(step)).longValueExact();
		} catch (final ArithmeticException e) {
			return null;
		}
	}

	private List<GeneratedKeyCounters.Result> synchronizeCounters(final List<TableRows> tables) throws SQLException {
		if (options.syncCounters() == SyncCounters.OFF) {
			return List.of();
		}
		final boolean explicit = options.syncCounters() == SyncCounters.ALWAYS;
		final boolean inspectOnly = !owned && !explicit && GeneratedKeyCounters.commitsImplicitly(dialect);
		final List<GeneratedKeyCounters.Result> results = new ArrayList<>();
		for (final TableRows rows : tables) {
			for (final Column column : loadedKeys(rows)) {
				final GeneratedKeyCounters.Result ahead = raisedAhead.get(column);
				if (ahead != null) {
					results.add(ahead);
					continue;
				}
				if (!inspectOnly) {
					results.add(GeneratedKeyCounters.synchronize(connection, rows.table(), column, null, explicit));
					continue;
				}
				final GeneratedKeyCounters.Result result = GeneratedKeyCounters.inspect(connection, rows.table(), column,
						null, false);
				results.add(result);
				if (result.action() == GeneratedKeyCounters.Action.BEHIND) {
					logger.warn(
							"The identity counter of {}.{} is at {}, but the loaded keys need {}. It is not raised,"
									+ " because that would commit the current transaction.{} An insert without a key can"
									+ " fail. Leave the key out of the file, run the test without a surrounding"
									+ " transaction, or use SyncCounters.ALWAYS, which gives up the rollback.",
							TableRows.displayName(rows.table()), column.getName(), result.before(), result.next(),
							separateFailure);
				}
			}
		}
		return results;
	}
}
