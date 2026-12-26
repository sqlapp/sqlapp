/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import static dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlTableOptions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlTable800Reader;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.util.DoubleKeyMap;

/**
 * MySQL 8.0 table reader with OceanBase column defaults and storage options.
 * <p>
 * {@code INFORMATION_SCHEMA} has no OceanBase storage options, and
 * {@code SHOW CREATE TABLE} would need one query per table. The options are
 * read for the whole table set with one query on the internal
 * {@code oceanbase.__all_table} catalog, joined with the tablegroups and, on
 * OceanBase 4.3, the column groups. Only values that differ from the OceanBase
 * defaults are kept; see {@link dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlTableOptions}.
 * The catalog requires {@code SELECT} on the {@code oceanbase} database. Without
 * it the options are skipped with a warning and the tables are still read.
 */
public class OceanBaseMySqlTableReader extends MySqlTable800Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new OceanBaseMySqlColumnReader(getDialect());
	}

	@Override
	protected void setMetadataDetail(final Connection connection, final ParametersContext context,
			final List<Table> tableList) throws SQLException {
		super.setMetadataDetail(connection, context, tableList);
		if (tableList.isEmpty())
			return;
		final DoubleKeyMap<String, String, Table> tables = SchemaUtils.toDoubleKeyMap(tableList);
		final String sql = getDialect() instanceof OceanBaseMySql43 ? "table_options43.sql" : "table_options.sql";
		try {
			execute(connection, getSqlNodeCache().getString(sql), context, new ResultSetNextHandler() {
				@Override
				public void handleResultSetNext(final ExResultSet rs) throws SQLException {
					final Table table = tables.get(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME"));
					if (table != null)
						setStorageOptions(rs, table);
				}
			});
		} catch (RuntimeException error) {
			if (!OceanBaseMySqlCatalogAccess.isDenied(error))
				throw error;
			logger.warn("OceanBase oceanbase.__all_table access denied; table storage options are skipped,"
					+ " the tables are read. Grant SELECT on the oceanbase database to read them.");
		}
	}

	/**
	 * Applies OceanBase storage options from a catalog row to the table.
	 *
	 * @param rs    a row of the table options query
	 * @param table the table it describes
	 * @throws SQLException if reading the result set fails
	 */
	protected void setStorageOptions(final ExResultSet rs, final Table table) throws SQLException {
		try {
			readStorageOptions(rs, table);
		} catch (final IllegalStateException e) {
			throw new IllegalStateException(e.getMessage() + ": " + table.getSchemaName() + "." + table.getName(), e);
		}
	}

	private void readStorageOptions(final ExResultSet rs, final Table table) throws SQLException {
		final String compression = getString(rs, "COMPRESSION");
		if (compression != null && !DEFAULT_COMPRESSION.equalsIgnoreCase(compression))
			table.getSpecifics().put(COMPRESSION, compression);
		final long blockSize = rs.getLong("BLOCK_SIZE");
		if (!rs.wasNull() && blockSize != DEFAULT_BLOCK_SIZE)
			table.getSpecifics().put(BLOCK_SIZE, String.valueOf(blockSize));
		final String tablegroup = getString(rs, "TABLEGROUP_NAME");
		if (tablegroup != null && !tablegroup.isEmpty())
			table.getSpecifics().put(TABLEGROUP, tablegroup);
		final long tableMode = rs.getLong("TABLE_MODE");
		final String mode = tableMode(tableMode);
		if (!DEFAULT_TABLE_MODE.equals(mode))
			table.getSpecifics().put(TABLE_MODE, mode);
		if ("HEAP".equals(organization(tableMode)))
			table.getSpecifics().put(ORGANIZATION, "HEAP");
		final String scope = duplicateScope(rs.getInt("DUPLICATE_SCOPE"));
		if (!DEFAULT_DUPLICATE_SCOPE.equals(scope))
			table.getSpecifics().put(DUPLICATE_SCOPE, scope);
		final String columnGroup = columnGroup(rs.getLong("ALL_COLUMNS"), rs.getLong("EACH_COLUMN"),
				rs.getLong("OTHER_GROUPS"));
		if (columnGroup != null)
			table.getSpecifics().put(COLUMN_GROUP, columnGroup);
	}
}
