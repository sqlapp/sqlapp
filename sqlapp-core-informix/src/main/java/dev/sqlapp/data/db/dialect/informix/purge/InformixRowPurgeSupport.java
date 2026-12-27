/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.informix.partition.InformixPartitionApplySupport;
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
 * Row purge on IBM Informix, checked on 14.10.
 * <p>
 * Informix has no row limit on {@code DELETE} and refuses {@code FIRST} in a
 * subquery, but accepts it in a derived table. A batch of a table that is not
 * fragmented deletes by {@code rowid}, so no key is needed
 * ({@link #ROWID_STRATEGY}):
 * </p>
 *
 * <pre>
 * DELETE FROM o.t WHERE rowid IN (SELECT x.r FROM (SELECT FIRST ? c.rowid AS r
 *   FROM o.t AS c WHERE &lt;predicate on c&gt;) AS x) AND &lt;predicate&gt;
 * </pre>
 *
 * A fragmented table has no {@code rowid}, so it needs a primary key or a
 * unique key of not null columns, and deletes by it ({@link #KEY_STRATEGY});
 * a key of several columns is matched with {@code EXISTS}. A batch waits for
 * row locks up to {@code SET LOCK MODE TO WAIT}, and checks the predicate again
 * on the rows it deletes: a row whose values another transaction changed while
 * the batch waited is kept. {@code skipLocked} is not supported. Raw tables,
 * whose changes are not logged, views, synonyms and external tables are
 * {@code UNSUPPORTED}.
 * <p>
 * The run lock is the in-JVM lock of partition maintenance, which the plan
 * reports as {@code IN_JVM_RUN_LOCK}; {@code statementTimeout} is the JDBC query
 * timeout. Privileges are not checked in advance. The metadata of every table
 * is read with four catalog queries for each {@value #CHUNK} tables.
 * </p>
 */
public class InformixRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of tables that are not fragmented, by {@code rowid}. */
	public static final RowPurgeBatchStrategy ROWID_STRATEGY = new RowPurgeBatchStrategy("informix-rowid-first",
			RowPurgeBatchStrategy.Identity.STATEMENT_ROW_LOCATOR, false, false);

	/** The batch strategy of fragmented tables, by a unique key. */
	public static final RowPurgeBatchStrategy KEY_STRATEGY = new RowPurgeBatchStrategy("informix-key-first",
			RowPurgeBatchStrategy.Identity.UNIQUE_KEY, false, true);

	/** Tables of one catalog query. */
	static final int CHUNK = 200;

	/** {@code systables.flags} of a raw table. */
	static final int RAW_TABLE_FLAG = 16;

	/** Lock wait, lock table overflow and busy errors. */
	private static final Set<Integer> LOCK_ERRORS = Set.of(-107, -113, -144, -154, -243, -244, -245, -246, -250,
			-263, -271, -291);

	/** ISAM error: deadlock detected. */
	private static final int DEADLOCK = -143;

	/** Unique, primary key and foreign key violations, including a delete a reference restricts. */
	private static final Set<Integer> CONSTRAINT_ERRORS = Set.of(-239, -268, -691, -692);

	private static final Set<Integer> CONNECTION_ERRORS = Set.of(-908, -25582, -79716);

	private final Dialect dialect;

	public InformixRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Object[]> found = new HashMap<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, Map<String, ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, List<String>> triggers = new HashMap<>();
		for (int from = 0; from < tables.size(); from += CHUNK) {
			List<Table> chunk = tables.subList(from, Math.min(tables.size(), from + CHUNK));
			query(connection, "SELECT TRIM(t.owner), TRIM(t.tabname), t.tabid, t.tabtype, t.flags, "
					+ "CASE WHEN EXISTS (SELECT 1 FROM \"informix\".sysfragments f WHERE f.tabid = t.tabid "
					+ "AND f.fragtype = 'T') THEN 1 ELSE 0 END FROM \"informix\".systables t WHERE "
					+ targets("t", chunk.size()), chunk,
					rs -> found.put(key(rs.getString(1), rs.getString(2)), new Object[] { rs.getLong(3),
							rs.getString(4), rs.getInt(5), rs.getInt(6) == 1 }));
			query(connection, "SELECT TRIM(t.owner), TRIM(t.tabname), TRIM(i.idxname) FROM \"informix\".sysindices i "
					+ "JOIN \"informix\".systables t ON t.tabid = i.tabid "
					+ "JOIN \"informix\".sysams a ON a.am_id = i.amid WHERE a.am_name = 'btree' AND ("
					+ targets("t", chunk.size()) + ")", chunk,
					rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
							.add(rs.getString(3)));
			query(connection, "SELECT TRIM(p.owner), TRIM(p.tabname), TRIM(c.constrname), TRIM(t.owner), "
					+ "TRIM(t.tabname), r.delrule FROM \"informix\".sysreferences r "
					+ "JOIN \"informix\".sysconstraints c ON c.constrid = r.constrid "
					+ "JOIN \"informix\".systables t ON t.tabid = c.tabid "
					+ "JOIN \"informix\".systables p ON p.tabid = r.ptabid WHERE " + targets("p", chunk.size()),
					chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
						fk.setSchemaName(rs.getString(4));
						fk.setTableName(rs.getString(5));
						fk.setDeleteRule(deleteRule(rs.getString(6)));
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new LinkedHashMap<>())
								.put(rs.getString(4) + "\n" + rs.getString(5) + "\n" + rs.getString(3), fk);
					});
			query(connection, "SELECT TRIM(t.owner), TRIM(t.tabname), TRIM(g.trigname) FROM \"informix\".systriggers g "
					+ "JOIN \"informix\".systables t ON t.tabid = g.tabid WHERE g.event = 'D' AND ("
					+ targets("t", chunk.size()) + ")", chunk,
					rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
							.add("trigger " + rs.getString(3)));
		}
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			Object[] row = found.get(key);
			if (row == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			RowPurgeTableMetadata.Kind kind = kind((String) row[1], (Integer) row[2], (Boolean) row[3], issues);
			// a constraint of Informix is checked by each statement unless a
			// transaction defers it, which row purge does not
			for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
				if (constraint.getEnforced() == null) {
					constraint.setEnforced(Boolean.TRUE);
				}
				if (Boolean.TRUE.equals(constraint.getEnforced()) && constraint.getValidated() == null)
					constraint.setValidated(Boolean.TRUE);
				if (constraint.getDeferrability() == null) {
					constraint.setDeferrability(Deferrability.NotDeferrable);
				}
			}
			Set<String> usable = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (index.getName() != null && usable.contains(index.getName().trim())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind, strategy(kind), rangeIndexes,
					List.copyOf(incoming.getOrDefault(key, Map.of()).values()), triggers.getOrDefault(key, List.of()),
					issues);
			// the id is the tabid, as in partition maintenance, whose run lock it names
			result.add(
					new Inspection(metadata, new TableIdentity((Long) row[0], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * @param tabtype    {@code systables.tabtype}
	 * @param flags      {@code systables.flags}
	 * @param fragmented the table has fragments ({@code sysfragments.fragtype = 'T'})
	 * @param issues     the issues of the table, to add to
	 * @return the kind of the table
	 */
	static RowPurgeTableMetadata.Kind kind(String tabtype, int flags, boolean fragmented,
			List<RowPurgePlanIssue> issues) {
		String reason = null;
		if (!"T".equals(tabtype == null ? null : tabtype.trim())) {
			reason = "an object of type " + tabtype + "; only tables are purged";
		} else if ((flags & RAW_TABLE_FLAG) != 0) {
			reason = "a raw table, whose changes are not logged and cannot be rolled back";
		}
		if (reason != null) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from " + reason));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return fragmented ? RowPurgeTableMetadata.Kind.PARTITIONED : RowPurgeTableMetadata.Kind.REGULAR;
	}

	static RowPurgeBatchStrategy strategy(RowPurgeTableMetadata.Kind kind) {
		return switch (kind) {
		case REGULAR -> ROWID_STRATEGY;
		case PARTITIONED -> KEY_STRATEGY;
		default -> null;
		};
	}

	private static CascadeRule deleteRule(String rule) {
		if (rule == null) {
			return null;
		}
		return switch (rule.trim()) {
		case "R" -> CascadeRule.Restrict;
		case "C" -> CascadeRule.Cascade;
		case "N" -> CascadeRule.SetNull;
		default -> null;
		};
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT t.tabid FROM \"informix\".systables t WHERE t.owner = ? AND t.tabname = ? AND t.tabtype = 'T'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), schemaName, tableName) : null;
			}
		}
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement candidates = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier, "c.");
		RowPurgeStatement target = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>();
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(candidates.parameters());
		parameters.addAll(target.parameters());
		String table = table(plan);
		String from = " FROM " + table + " AS c WHERE " + candidates.sql() + ") AS x)";
		String sql;
		if (ROWID_STRATEGY.id().equals(plan.target().batchStrategy())) {
			sql = "DELETE FROM " + table + " WHERE rowid IN (SELECT x.r FROM (SELECT FIRST ? c.rowid AS r" + from;
		} else {
			List<String> keys = plan.target().rowIdentityColumns().stream().map(dialect::quoteIdentifier).toList();
			if (keys.size() == 1) {
				sql = "DELETE FROM " + table + " WHERE " + keys.get(0) + " IN (SELECT x." + keys.get(0)
						+ " FROM (SELECT FIRST ? c." + keys.get(0) + from;
			} else {
				String outer = dialect.quoteIdentifier(plan.target().tableName());
				List<String> match = new ArrayList<>();
				for (String key : keys) {
					match.add("x." + key + " = " + outer + "." + key);
				}
				sql = "DELETE FROM " + table + " WHERE EXISTS (SELECT 1 FROM (SELECT FIRST ? "
						+ String.join(", ", keys.stream().map(k -> "c." + k).toList()) + " FROM " + table
						+ " AS c WHERE " + candidates.sql() + ") AS x WHERE " + String.join(" AND ", match) + ")";
			}
		}
		return new RowPurgeStatement(sql + " AND " + target.sql(), parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>();
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(predicate.parameters());
		return new RowPurgeStatement("SELECT COUNT(*) FROM (SELECT FIRST ? 1 AS o FROM " + table(plan) + " WHERE "
				+ predicate.sql() + ") AS s", parameters);
	}

	/** The run lock is always in the JVM. */
	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof SQLTransientConnectionException || t instanceof SQLNonTransientConnectionException) {
				return FailureKind.CONNECTION;
			}
			if (t instanceof SQLException sql) {
				int code = sql.getErrorCode();
				if (code == DEADLOCK) {
					return FailureKind.DEADLOCK;
				}
				if (LOCK_ERRORS.contains(code)) {
					return FailureKind.LOCK_TIMEOUT;
				}
				if (code == InformixPartitionApplySupport.SQLCODE_QUERY_TIMEOUT || code == -213) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (CONSTRAINT_ERRORS.contains(code)) {
					return FailureKind.CONSTRAINT;
				}
				if (CONNECTION_ERRORS.contains(code)) {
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

	/** {@code (a.owner = ? AND a.tabname = ?) OR ...}: Informix has no row value {@code IN}. */
	static String targets(String alias, int count) {
		StringBuilder builder = new StringBuilder();
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "" : " OR ").append('(').append(alias).append(".owner = ? AND ").append(alias)
					.append(".tabname = ?)");
		}
		return builder.toString();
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
