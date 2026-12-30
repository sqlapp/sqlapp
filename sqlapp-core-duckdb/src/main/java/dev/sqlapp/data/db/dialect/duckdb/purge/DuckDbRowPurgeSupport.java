/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on DuckDB, checked on 2.0. A batch is
 * {@code DELETE FROM s.t WHERE rowid IN (SELECT rowid FROM s.t WHERE <predicate> LIMIT ?) AND <predicate>}:
 * no key is needed. {@code skipLocked} is not supported, and DuckDB does not
 * wait for a lock: a write that conflicts with another transaction fails at
 * once and is retried as a lock timeout. That conflict is found only when the
 * other transaction changed an indexed column: a change to any other column,
 * not yet committed, is not seen, and the row is deleted with the change lost.
 * Each plan warns of this with {@code CONCURRENT_UPDATE_UNDETECTED}.
 * <p>
 * DuckDB scans a range of the expiry column with zone maps (the minimum and
 * maximum of each row group), not with an index: an ART index serves equality
 * lookups only. No index is reported as a range index, so a policy plans only
 * with {@code requireIndex: false}. The scan is cheap when the rows are stored
 * roughly in expiry order, as rows appended over time are.
 * <p>
 * DuckDB has no triggers and its foreign keys have no actions, so a referenced
 * row cannot be deleted. The metadata of every table is read with two catalog
 * queries.
 */
public class DuckDbRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of DuckDB. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("duckdb-rowid-in",
			RowPurgeBatchStrategy.Identity.STATEMENT_ROW_LOCATOR, false, false);

	/** Default auto batch size for DuckDB columnar tables. */
	static final int COLUMNAR_BATCH_SIZE = 50000;

	/**
	 * DuckDB stores tables in columnar row groups (122,880 rows by default).
	 */
	static final RowPurgePlanIssue COLUMN_STORE = new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
			RowPurgePlanIssue.Code.COLUMN_STORE_TABLE,
			"DuckDB stores tables in columnar row groups: consider CHECKPOINT after large purges or partitioning");

	/**
	 * DuckDB detects that a row it deletes was changed by another transaction
	 * that has not committed only when the change is to an indexed column: a
	 * change to any other column is lost with the row (checked on 2.0.1).
	 */
	static final RowPurgePlanIssue UNDETECTED_UPDATES = new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
			RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED,
			"DuckDB does not detect an uncommitted change of another transaction to a column without an index: "
					+ "such a row may be deleted and the change lost; run when no other connection writes the table");

	private final Dialect dialect;

	public DuckDbRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Long> found = new HashMap<>();
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		String in = in(tables.size());
		query(connection, "SELECT schema_name, table_name, table_oid FROM duckdb_tables() "
				+ "WHERE database_name = current_database() AND NOT temporary AND (schema_name, table_name) IN " + in,
				tables, rs -> found.put(key(rs.getString(1), rs.getString(2)), rs.getLong(3)));
		// a foreign key of DuckDB names its referenced table without a schema
		query(connection, "SELECT c.schema_name, c.referenced_table, c.constraint_name, c.schema_name, c.table_name "
				+ "FROM duckdb_constraints() c WHERE c.database_name = current_database() "
				+ "AND c.constraint_type = 'FOREIGN KEY' AND (c.schema_name, c.referenced_table) IN " + in, tables,
				rs -> {
					ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
					fk.setSchemaName(rs.getString(4));
					fk.setTableName(rs.getString(5));
					fk.setDeleteRule(CascadeRule.Restrict);
					incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
				});
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			Long oid = found.get(key);
			if (oid == null) {
				continue;
			}
			Set<String> rangeIndexes = new HashSet<>();
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR,
					STRATEGY, rangeIndexes, incoming.getOrDefault(key, List.of()), List.of(),
					List.of(UNDETECTED_UPDATES, COLUMN_STORE), COLUMNAR_BATCH_SIZE);
			result.add(new Inspection(metadata, new TableIdentity(oid, table.getSchemaName(), table.getName(),
					DuckDbMaintenanceSessionSupport.uid(table.getSchemaName(), table.getName()))));
		}
		return result;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return DuckDbMaintenanceSessionSupport.table(connection, schemaName, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(predicate.parameters());
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE rowid IN (SELECT rowid FROM " + table(plan)
				+ " WHERE " + predicate.sql() + " LIMIT ?) AND " + predicate.sql(), parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement(
				"SELECT COUNT(*) FROM (SELECT 1 FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?) s",
				parameters);
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	/**
	 * DuckDB reports no SQL state: the class of the error starts its message,
	 * such as {@code Constraint Error:} or {@code TransactionContext Error:}.
	 */
	@Override
	public FailureKind classify(SQLException e) {
		if (e instanceof SQLTimeoutException) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		String message = String.valueOf(e.getMessage());
		if (message.startsWith("Constraint Error:")) {
			return FailureKind.CONSTRAINT;
		}
		if (message.startsWith("TransactionContext Error:") && message.contains("Conflict")) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (message.startsWith("INTERRUPT Error:")) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return RowPurgeSupport.super.classify(e);
	}

	private String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().schemaName()) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
	}

	private static String key(String schema, String table) {
		return schema + "\n" + table;
	}

	private static String in(int count) {
		StringBuilder builder = new StringBuilder("(");
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "(?, ?)" : ", (?, ?)");
		}
		return builder.append(')').toString();
	}

	@FunctionalInterface
	private interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	private static void query(Connection connection, String sql, List<Table> tables, RowHandler handler)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			int index = 1;
			for (Table table : tables) {
				statement.setString(index++, table.getSchemaName());
				statement.setString(index++, table.getName());
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					handler.row(rs);
				}
			}
		}
	}
}
