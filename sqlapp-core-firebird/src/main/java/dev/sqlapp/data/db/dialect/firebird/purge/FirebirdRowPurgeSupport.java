/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.purge;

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
 * Row purge on Firebird 4.0 and later, checked on 4.0 and 5.0. A batch is
 * {@code DELETE FROM t WHERE <predicate> ROWS ?}: the predicate is on the
 * deleted rows themselves, and no unique key is needed. Only persistent tables
 * are supported; views, external tables, virtual tables and global temporary
 * tables are not. An active index on columns counts for the expiry column,
 * ascending or descending; an expression index does not, nor, on Firebird 5.0,
 * a partial index. {@code skipLocked} is not supported. The run lock is in this
 * JVM only. The metadata of every table is read with four catalog queries.
 * <p>
 * Firebird before 6.0 has no schemas: tables are named without one.
 * </p>
 */
public class FirebirdRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of Firebird. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("firebird-delete-rows",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, false);

	/** The condition on {@code RDB$RELATIONS r} of a persistent user table. */
	static final String PERSISTENT = "COALESCE(r.RDB$RELATION_TYPE, 0) = 0 AND r.RDB$VIEW_BLR IS NULL "
			+ "AND r.RDB$EXTERNAL_FILE IS NULL AND COALESCE(r.RDB$SYSTEM_FLAG, 0) = 0";

	/** {@code isc_deadlock}: a lock wait that timed out, or a deadlock. */
	public static final int ISC_DEADLOCK = 335544336;

	/** {@code isc_lock_timeout}. */
	public static final int ISC_LOCK_TIMEOUT = 335544510;

	/** {@code isc_lock_conflict}. */
	public static final int ISC_LOCK_CONFLICT = 335544345;

	/** {@code isc_update_conflict}. */
	public static final int ISC_UPDATE_CONFLICT = 335544451;

	private static final int CHUNK = 500;

	private final Dialect dialect;

	private final boolean partialIndexes;

	/**
	 * @param dialect        dialect, to quote names
	 * @param partialIndexes whether {@code RDB$INDICES.RDB$CONDITION_SOURCE}
	 *                       exists (Firebird 5.0 and later)
	 */
	public FirebirdRowPurgeSupport(Dialect dialect, boolean partialIndexes) {
		this.dialect = dialect;
		this.partialIndexes = partialIndexes;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Long> ids = new HashMap<>();
		Set<String> persistent = new HashSet<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, List<String>> triggers = new HashMap<>();
		List<String> names = tables.stream().map(Table::getName).distinct().toList();
		for (int from = 0; from < names.size(); from += CHUNK) {
			List<String> chunk = names.subList(from, Math.min(names.size(), from + CHUNK));
			String in = in(chunk.size());
			query(connection, "SELECT TRIM(r.RDB$RELATION_NAME), r.RDB$RELATION_ID, CASE WHEN " + PERSISTENT
					+ " THEN 1 ELSE 0 END FROM RDB$RELATIONS r WHERE r.RDB$RELATION_NAME IN " + in, chunk, rs -> {
						ids.put(rs.getString(1), rs.getLong(2));
						if (rs.getInt(3) == 1) {
							persistent.add(rs.getString(1));
						}
					});
			query(connection,
					"SELECT TRIM(i.RDB$RELATION_NAME), TRIM(i.RDB$INDEX_NAME) FROM RDB$INDICES i "
							+ "WHERE COALESCE(i.RDB$INDEX_INACTIVE, 0) = 0 AND i.RDB$EXPRESSION_BLR IS NULL "
							+ (partialIndexes ? "AND i.RDB$CONDITION_BLR IS NULL " : "")
							+ "AND i.RDB$RELATION_NAME IN " + in,
					chunk, rs -> indexes.computeIfAbsent(rs.getString(1), k -> new HashSet<>()).add(rs.getString(2)));
			query(connection, "SELECT TRIM(pk.RDB$RELATION_NAME), TRIM(fk.RDB$CONSTRAINT_NAME), "
					+ "TRIM(fk.RDB$RELATION_NAME), TRIM(rc.RDB$DELETE_RULE) FROM RDB$REF_CONSTRAINTS rc "
					+ "JOIN RDB$RELATION_CONSTRAINTS fk ON fk.RDB$CONSTRAINT_NAME = rc.RDB$CONSTRAINT_NAME "
					+ "JOIN RDB$RELATION_CONSTRAINTS pk ON pk.RDB$CONSTRAINT_NAME = rc.RDB$CONST_NAME_UQ "
					+ "WHERE pk.RDB$RELATION_NAME IN " + in, chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(2));
						fk.setTableName(rs.getString(3));
						fk.setDeleteRule(CascadeRule.parse(rs.getString(4)));
						incoming.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(fk);
					});
			query(connection, "SELECT TRIM(t.RDB$RELATION_NAME), TRIM(t.RDB$TRIGGER_NAME), t.RDB$TRIGGER_TYPE "
					+ "FROM RDB$TRIGGERS t WHERE COALESCE(t.RDB$SYSTEM_FLAG, 0) = 0 "
					+ "AND COALESCE(t.RDB$TRIGGER_INACTIVE, 0) = 0 AND t.RDB$RELATION_NAME IN " + in, chunk, rs -> {
						if (firesOnDelete(rs.getLong(3))) {
							triggers.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
						}
					});
		}
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String name = table.getName();
			Long id = ids.get(name);
			if (id == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			boolean regular = persistent.contains(name);
			if (!regular) {
				issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
						"Row purge deletes only from a persistent table, not a view, external, virtual or "
								+ "global temporary table"));
			}
			// Firebird constraints are not deferrable: each statement checks them
			for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
				constraint.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
				constraint.setDeferrability(Deferrability.NotDeferrable);
			}
			Set<String> found = indexes.getOrDefault(name, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (found.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table,
					regular ? RowPurgeTableMetadata.Kind.REGULAR : RowPurgeTableMetadata.Kind.UNSUPPORTED,
					regular ? STRATEGY : null, rangeIndexes, incoming.getOrDefault(name, List.of()),
					triggers.getOrDefault(name, List.of()), issues);
			result.add(new Inspection(metadata, new TableIdentity(id, table.getSchemaName(), name)));
		}
		return result;
	}

	/**
	 * A table trigger fires on {@code DELETE} when one of its three action slots
	 * is {@code 3}: {@code RDB$TRIGGER_TYPE} is the slots, two bits each from
	 * bit 1, less one for a {@code BEFORE} trigger. Database and DDL triggers
	 * (from 8192) are not table triggers.
	 */
	static boolean firesOnDelete(long type) {
		if (type <= 0 || type >= 8192) {
			return false;
		}
		long slots = (type & 1) == 1 ? type + 1 : type;
		return ((slots >> 1) & 3) == 3 || ((slots >> 3) & 3) == 3 || ((slots >> 5) & 3) == 3;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return FirebirdMaintenanceSessionSupport.table(connection, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " ROWS ?",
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
		return new RowPurgeStatement("SELECT COUNT(*) FROM (SELECT 1 AS o FROM " + table(plan) + " WHERE "
				+ predicate.sql() + " ROWS ?) s", parameters);
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	/**
	 * Firebird reports a lock wait that timed out and a deadlock alike, as
	 * {@code isc_deadlock} with an update or lock conflict: both are
	 * {@code LOCK_TIMEOUT}, and the batch is retried. A statement timeout is
	 * {@code HY008}.
	 */
	@Override
	public FailureKind classify(SQLException e) {
		int code = e.getErrorCode();
		if (code == ISC_DEADLOCK || code == ISC_LOCK_TIMEOUT || code == ISC_LOCK_CONFLICT
				|| code == ISC_UPDATE_CONFLICT) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if ("HY008".equals(e.getSQLState())) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return RowPurgeSupport.super.classify(e);
	}

	private String table(RowPurgePlan plan) {
		String table = dialect.quoteIdentifier(plan.target().tableName());
		return plan.target().schemaName() == null ? table
				: dialect.quoteIdentifier(plan.target().schemaName()) + "." + table;
	}

	private static String in(int count) {
		StringBuilder builder = new StringBuilder("(");
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "?" : ", ?");
		}
		return builder.append(')').toString();
	}

	@FunctionalInterface
	private interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	private static void query(Connection connection, String sql, List<String> names, RowHandler handler)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			int index = 1;
			for (String name : names) {
				statement.setString(index++, name);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					handler.row(rs);
				}
			}
		}
	}
}
