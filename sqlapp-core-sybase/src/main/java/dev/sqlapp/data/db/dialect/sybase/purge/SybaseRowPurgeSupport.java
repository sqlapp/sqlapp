/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeMaintenance;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on SAP ASE 15.7 and later.
 * <p>
 * {@code TOP} of ASE takes only a literal, so a batch limits its rows with
 * {@code set rowcount}, which takes a variable:
 * {@code declare @n int select @n = ? set rowcount @n delete from s.t where <predicate> set rowcount 0}.
 * The predicate is on the deleted rows themselves, so no key is needed. A batch
 * that fails leaves the row count on the session; the session support sets it
 * back to {@code 0} after each table.
 * </p>
 * <p>
 * {@code set rowcount} also limits the statements of a trigger, so a table with
 * an enabled delete trigger is {@code UNSUPPORTED}: the trigger would change
 * only part of its rows without an error. ASE declares foreign keys without a
 * delete action, so an incoming key restricts the delete. {@code skipLocked} is
 * unsupported. The bounded count counts every matching row, as {@code TOP} cannot
 * take the limit either.
 * </p>
 * <p>
 * The cutoff and the filter values are bound as {@code java.sql} values,
 * because jTDS does not bind {@code java.time} values. The run lock is kept in
 * this JVM ({@link SybaseMaintenanceSessionSupport}). The metadata of every
 * table is read with four catalog queries for each {@value #CHUNK} tables.
 * </p>
 */
public class SybaseRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of SAP ASE. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("sybase-set-rowcount",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	/** Tables of one catalog query. */
	static final int CHUNK = 200;

	private static final int ERROR_DEADLOCK = 1205;
	private static final int ERROR_LOCK_TIMEOUT = 12205;
	private static final int ERROR_REFERENCE = 547;

	/** {@code sysobjects.sysstat2} of a table: its {@code deltrig} is disabled. */
	private static final int DELETE_TRIGGER_DISABLED = 0x200000;
	/** {@code sysconstraints.status} of a trigger: it fires on delete. */
	private static final int TRIGGER_ON_DELETE = 0x200;
	/** {@code sysconstraints.status} of a trigger: it is disabled. */
	private static final int TRIGGER_DISABLED = 0x1000;

	private final Dialect dialect;

	public SybaseRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, long[]> found = new HashMap<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, Set<String>> triggers = new HashMap<>();
		for (int from = 0; from < tables.size(); from += CHUNK) {
			List<Table> chunk = tables.subList(from, Math.min(tables.size(), from + CHUNK));
			String names = names("u", "o", chunk.size());
			String target = "FROM sysobjects o JOIN sysusers u ON u.uid = o.uid ";
			// the data partitions of a table are the rows of indid 0 or, with an
			// all-pages clustered index, 1
			query(connection, "SELECT u.name, o.name, o.id, (SELECT count(*) FROM syspartitions p "
					+ "WHERE p.id = o.id AND p.indid IN (0, 1)) " + target + "WHERE o.type = 'U' AND " + names, chunk, 1,
					rs -> found.put(key(rs.getString(1), rs.getString(2)), new long[] { rs.getLong(3), rs.getLong(4) }));
			query(connection,
					"SELECT u.name, o.name, i.name " + target
							+ "JOIN sysindexes i ON i.id = o.id AND i.indid BETWEEN 1 AND 249 WHERE o.type = 'U' AND "
							+ names,
					chunk, 1, rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
							.add(rs.getString(3)));
			// a key from another database has its child outside this catalog
			query(connection,
					"SELECT u.name, o.name, object_name(r.constrid), cu.name, c.name, isnull(r.frgndbname, db_name()) "
							+ "FROM sysreferences r JOIN sysobjects o ON o.id = r.reftabid "
							+ "JOIN sysusers u ON u.uid = o.uid LEFT JOIN sysobjects c ON c.id = r.tableid "
							+ "AND r.frgndbname IS NULL LEFT JOIN sysusers cu ON cu.uid = c.uid WHERE " + names,
					chunk, 1, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
						fk.setCatalogName(rs.getString(6));
						fk.setSchemaName(rs.getString(4));
						fk.setTableName(rs.getString(5) == null ? "?" : rs.getString(5));
						fk.setDeleteRule(CascadeRule.Restrict);
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
					});
			// the first delete trigger is sysobjects.deltrig of the table, further
			// ones (ASE 16) are in sysconstraints, as sp_helptrigger reads them
			query(connection,
					"SELECT u.name, o.name, object_name(o.deltrig) " + target + "WHERE o.type = 'U' AND o.deltrig <> 0 "
							+ "AND (o.sysstat2 & " + DELETE_TRIGGER_DISABLED + ") = 0 AND " + names
							+ " UNION ALL SELECT u.name, o.name, object_name(c.constrid) FROM sysconstraints c "
							+ "JOIN sysobjects o ON o.id = c.tableid JOIN sysusers u ON u.uid = o.uid WHERE (c.status & "
							+ TRIGGER_ON_DELETE + ") <> 0 AND (c.status & " + TRIGGER_DISABLED + ") = 0 AND " + names,
					chunk, 2, rs -> triggers
							.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new LinkedHashSet<>())
							.add(rs.getString(3)));
		}
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			long[] row = found.get(key);
			if (row == null) {
				continue;
			}
			List<String> deleteTriggers = List.copyOf(triggers.getOrDefault(key, Set.of()));
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			RowPurgeTableMetadata.Kind kind = kind(row[1], deleteTriggers, issues);
			Set<String> usable = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (usable.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : STRATEGY, rangeIndexes,
					incoming.getOrDefault(key, List.of()), deleteTriggers, issues);
			// the id is the object id, which names the run lock
			result.add(new Inspection(metadata, new TableIdentity(row[0], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * @param partitions     the data partitions of the table
	 * @param deleteTriggers its enabled delete triggers
	 * @return the kind of the table
	 */
	public RowPurgeTableMetadata.Kind kind(long partitions, List<String> deleteTriggers,
			List<RowPurgePlanIssue> issues) {
		if (!deleteTriggers.isEmpty()) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from a table with an enabled delete trigger on SAP ASE: "
							+ "set rowcount, which limits a batch, also limits the statements of the trigger "
							+ String.join(", ", deleteTriggers)));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return partitions > 1 ? RowPurgeTableMetadata.Kind.PARTITIONED : RowPurgeTableMetadata.Kind.REGULAR;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return SybaseMaintenanceSessionSupport.table(connection, schemaName, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = predicate(plan);
		List<Object> parameters = new ArrayList<>();
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(predicate.parameters());
		return new RowPurgeStatement("declare @n int select @n = ? set rowcount @n delete from " + table(plan)
				+ " where " + predicate.sql() + " set rowcount 0", parameters);
	}

	/** Both counts count every matching row: {@code TOP} takes no parameter. */
	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = predicate(plan);
		return new RowPurgeStatement("SELECT count_big(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
				predicate.parameters());
	}

	/**
	 * The shared predicate with the cutoff and the filter values as
	 * {@code java.sql} values.
	 */
	RowPurgeStatement predicate(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>();
		for (Object parameter : predicate.parameters()) {
			parameters.add(parameter == RowPurgeStatement.Marker.CUTOFF ? RowPurgeStatement.Marker.JDBC_CUTOFF
					: RowPurgeMaintenance.jdbcValue(parameter));
		}
		return new RowPurgeStatement(predicate.sql(), parameters);
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable current = e; current != null; current = current.getCause()) {
			if (current instanceof SQLTimeoutException) {
				return FailureKind.STATEMENT_TIMEOUT;
			}
			if (current instanceof SQLException sql) {
				int code = sql.getErrorCode();
				String state = sql.getSQLState();
				if (code == ERROR_DEADLOCK) {
					return FailureKind.DEADLOCK;
				}
				if (code == ERROR_LOCK_TIMEOUT) {
					return FailureKind.LOCK_TIMEOUT;
				}
				// jTDS reports the JDBC query timeout as HYT00 or a cancel as HY008
				if ("HYT00".equals(state) || "HY008".equals(state)) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == ERROR_REFERENCE) {
					return FailureKind.CONSTRAINT;
				}
				if (state != null && state.startsWith("08")) {
					return FailureKind.CONNECTION;
				}
			}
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

	/** {@code ((u.name = ? AND o.name = ?) OR ...)} for {@code count} tables. */
	static String names(String user, String object, int count) {
		StringBuilder builder = new StringBuilder("(");
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "" : " OR ").append('(').append(user).append(".name = ? AND ").append(object)
					.append(".name = ?)");
		}
		return builder.append(')').toString();
	}

	@FunctionalInterface
	private interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	/** @param times how often the names are bound, once for each list in the query */
	private static void query(Connection connection, String sql, List<Table> tables, int times, RowHandler handler)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			int index = 1;
			for (int time = 0; time < times; time++) {
				for (Table table : tables) {
					statement.setString(index++, table.getSchemaName());
					statement.setString(index++, table.getName());
				}
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					handler.row(rs);
				}
			}
		}
	}
}
