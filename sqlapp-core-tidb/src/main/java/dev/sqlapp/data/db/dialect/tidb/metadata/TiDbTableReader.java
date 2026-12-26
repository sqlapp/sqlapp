/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlTable800Reader;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * MySQL 8.0 table reader with the TiDB physical options of
 * {@code information_schema.TABLES}, read in the same query:
 * {@code TIDB_PK_TYPE} becomes the {@link TiDB#CLUSTERED} specifics of the
 * primary key, and {@code TIDB_ROW_ID_SHARDING_INFO} the
 * {@link TiDB#AUTO_RANDOM} specifics of the primary key column or the
 * {@link TiDB#SHARD_ROW_ID_BITS} specifics of the table. An unrecognized
 * sharding description fails instead of being dropped.
 */
public class TiDbTableReader extends MySqlTable800Reader {
	private static final Pattern AUTO_RANDOM = Pattern.compile("PK_AUTO_RANDOM_BITS=(\\d+)(?:,\\s*RANGE BITS=(\\d+))?",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern SHARD_BITS = Pattern.compile("SHARD_BITS=(\\d+)", Pattern.CASE_INSENSITIVE);
	private static final Pattern NOT_SHARDED = Pattern.compile("NOT_SHARDED(?:\\(PK_IS_HANDLE\\))?",
			Pattern.CASE_INSENSITIVE);

	/** Physical options per read table until its primary key is read. */
	private final Map<Table, Options> pending = Collections.synchronizedMap(new IdentityHashMap<>());

	private record Options(String pkType, String autoRandom) {
	}

	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	protected TiDbTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Table createTable(final ExResultSet rs) throws SQLException {
		final Table table = super.createTable(rs);
		if (!"BASE TABLE".equalsIgnoreCase(getString(rs, "TABLE_TYPE"))) {
			return table;
		}
		final String pkType = getString(rs, "TIDB_PK_TYPE");
		String placement = getString(rs, "TIDB_PLACEMENT_POLICY_NAME");
		if (placement != null && !placement.isBlank()) table.getSpecifics().put(TiDB.PLACEMENT_POLICY, placement);
		final String sharding = getString(rs, "TIDB_ROW_ID_SHARDING_INFO");
		String autoRandom = null;
		if (sharding != null) {
			final Matcher random = AUTO_RANDOM.matcher(sharding.trim());
			final Matcher shard = SHARD_BITS.matcher(sharding.trim());
			if (random.matches()) {
				autoRandom = random.group(2) == null ? random.group(1) : random.group(1) + ", " + random.group(2);
			} else if (shard.matches()) {
				table.getSpecifics().put(TiDB.SHARD_ROW_ID_BITS, shard.group(1));
			} else if (!NOT_SHARDED.matcher(sharding.trim()).matches()) {
				throw new IllegalStateException("Unrecognized TiDB TIDB_ROW_ID_SHARDING_INFO '" + sharding
						+ "' of table " + table.getSchemaName() + "." + table.getName());
			}
		}
		if (pkType != null || autoRandom != null) {
			pending.put(table, new Options(pkType == null ? null : pkType.trim().toUpperCase(Locale.ROOT), autoRandom));
		}
		return table;
	}

	@Override
	protected void setMetadataDetail(final Connection connection, final ParametersContext context,
			final List<Table> tableList) throws SQLException {
		try {
			super.setMetadataDetail(connection, context, tableList);
			for (final Table table : tableList) {
				final Options options = pending.get(table);
				if (options != null) {
					apply(table, options);
				}
			}
			if (((dev.sqlapp.data.db.dialect.tidb.TiDb75) getDialect()).isReadExtendedTableOptions()) {
				try (var statement = connection.createStatement()) {
					for (Table table : tableList) {
						try (var rows = statement.executeQuery("SHOW CREATE TABLE " + getDialect().quoteIdentifier(table.getSchemaName())
								+ "." + getDialect().quoteIdentifier(table.getName()))) {
							if (!rows.next()) throw new SQLException("No TiDB DDL returned for " + table.getName());
							TiDbExtendedTableOptions.read(table, rows.getString(2));
						}
					}
				}
				readTiFlash(connection, tableList);
			}
		} finally {
			tableList.forEach(pending::remove);
		}
	}

	private void readTiFlash(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) return;
		Map<String, Table> byName = new java.util.HashMap<>();
		String in = String.join(",", java.util.Collections.nCopies(tables.size(), "(?,?)"));
		try (var statement = connection.prepareStatement("SELECT TABLE_SCHEMA,TABLE_NAME,REPLICA_COUNT,LOCATION_LABELS"
				+ " FROM information_schema.TIFLASH_REPLICA WHERE (TABLE_SCHEMA,TABLE_NAME) IN (" + in + ")")) {
			int i = 1;
			for (Table table : tables) {
				byName.put(table.getSchemaName() + "\u0000" + table.getName(), table);
				statement.setString(i++, table.getSchemaName());
				statement.setString(i++, table.getName());
			}
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					Table table = byName.get(rows.getString(1) + "\u0000" + rows.getString(2));
					if (table == null) throw new SQLException("Unexpected TiDB TiFlash metadata table");
					table.getSpecifics().put(TiDB.TIFLASH_REPLICAS, rows.getString(3));
					String labels = rows.getString(4);
					if (labels != null && !labels.isEmpty()) table.getSpecifics().put(TiDB.TIFLASH_LABELS, labels);
				}
			}
		}
	}

	private static void apply(final Table table, final Options options) {
		final UniqueConstraint primaryKey = table.getConstraints().getPrimaryKeyConstraint();
		if (primaryKey == null) {
			if (options.autoRandom() != null) {
				throw new IllegalStateException(
						"TiDB reports AUTO_RANDOM for table " + table.getName() + " without a primary key");
			}
			return;
		}
		if (options.pkType() != null) {
			primaryKey.getSpecifics().put(TiDB.CLUSTERED, options.pkType());
		}
		if (options.autoRandom() != null) {
			if (primaryKey.getColumns().size() != 1) {
				throw new IllegalStateException("TiDB reports AUTO_RANDOM for table " + table.getName()
						+ " whose primary key has " + primaryKey.getColumns().size() + " columns");
			}
			final Column column = table.getColumns().get(primaryKey.getColumns().get(0).getName());
			if (column == null) {
				throw new IllegalStateException("AUTO_RANDOM primary key column of table " + table.getName()
						+ " was not read: " + primaryKey.getColumns().get(0).getName());
			}
			column.getSpecifics().put(TiDB.AUTO_RANDOM, options.autoRandom());
		}
	}

	@Override
	protected dev.sqlapp.data.db.metadata.ColumnReader newColumnReader() {
		return getDialect() instanceof dev.sqlapp.data.db.dialect.tidb.TiDb76 ? super.newColumnReader()
				: new TiDb75ColumnReader(getDialect());
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return getDialect() instanceof dev.sqlapp.data.db.dialect.tidb.TiDb76 ? new TiDbCheckConstraintReader(getDialect())
				: new TiDb75CheckConstraintReader(getDialect());
	}
}
