/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Row purge on HSQLDB 2.4 and later, checked on 2.7. A batch is
 * {@code DELETE FROM s.t WHERE <predicate> LIMIT ?}: the predicate is on the
 * deleted rows themselves, and no unique key is needed. {@code skipLocked} is
 * not supported. Every index of HSQLDB is ordered and can serve a range of the
 * expiry column. The run lock is in this JVM only, and HSQLDB has no lock wait
 * timeout: a batch that waits for a lock is ended by the statement timeout
 * alone. The metadata of every table is read with four catalog queries.
 */
public class HsqlRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of HSQLDB. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("hsqldb-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, false);

	private final Dialect dialect;

	public HsqlRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, String> types = new HashMap<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, List<String>> triggers = new HashMap<>();
		String in = in(tables.size());
		query(connection, "SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES WHERE "
				+ "(TABLE_SCHEMA, TABLE_NAME) IN " + in, tables,
				rs -> types.put(key(rs.getString(1), rs.getString(2)), rs.getString(3)));
		query(connection, "SELECT DISTINCT TABLE_SCHEM, TABLE_NAME, INDEX_NAME FROM INFORMATION_SCHEMA.SYSTEM_INDEXINFO "
				+ "WHERE (TABLE_SCHEM, TABLE_NAME) IN " + in, tables,
				rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
						.add(rs.getString(3)));
		query(connection, "SELECT pk.TABLE_SCHEMA, pk.TABLE_NAME, fk.CONSTRAINT_NAME, fk.TABLE_SCHEMA, fk.TABLE_NAME, "
				+ "rc.DELETE_RULE FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS rc "
				+ "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS fk ON fk.CONSTRAINT_SCHEMA = rc.CONSTRAINT_SCHEMA "
				+ "AND fk.CONSTRAINT_NAME = rc.CONSTRAINT_NAME "
				+ "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS pk ON pk.CONSTRAINT_SCHEMA = rc.UNIQUE_CONSTRAINT_SCHEMA "
				+ "AND pk.CONSTRAINT_NAME = rc.UNIQUE_CONSTRAINT_NAME WHERE (pk.TABLE_SCHEMA, pk.TABLE_NAME) IN " + in,
				tables, rs -> {
					ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
					fk.setSchemaName(rs.getString(4));
					fk.setTableName(rs.getString(5));
					fk.setDeleteRule(CascadeRule.parse(rs.getString(6)));
					incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
				});
		query(connection, "SELECT EVENT_OBJECT_SCHEMA, EVENT_OBJECT_TABLE, TRIGGER_NAME FROM INFORMATION_SCHEMA.TRIGGERS "
				+ "WHERE EVENT_MANIPULATION = 'DELETE' AND (EVENT_OBJECT_SCHEMA, EVENT_OBJECT_TABLE) IN " + in, tables,
				rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
						.add(rs.getString(3)));
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			String type = types.get(key);
			if (type == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			boolean regular = "BASE TABLE".equals(type);
			if (!regular) {
				issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
						"Row purge does not delete from a table of type " + type));
			}
			// HSQLDB has no deferrable constraint: every key is checked by each statement
			for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
				constraint.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
				constraint.setDeferrability(Deferrability.NotDeferrable);
			}
			Set<String> found = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (found.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table,
					regular ? RowPurgeTableMetadata.Kind.REGULAR : RowPurgeTableMetadata.Kind.UNSUPPORTED,
					regular ? STRATEGY : null, rangeIndexes, incoming.getOrDefault(key, List.of()),
					triggers.getOrDefault(key, List.of()), issues);
			result.add(new Inspection(metadata, new TableIdentity(0, table.getSchemaName(), table.getName(),
					HsqlMaintenanceSessionSupport.uid(table.getSchemaName(), table.getName()))));
		}
		return result;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return HsqlMaintenanceSessionSupport.table(connection, schemaName, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?",
				parameters);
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

	@Override
	public FailureKind classify(SQLException e) {
		String state = e.getSQLState();
		if ("HYT00".equals(state) || "HYT01".equals(state) || e instanceof java.sql.SQLTimeoutException) {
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
