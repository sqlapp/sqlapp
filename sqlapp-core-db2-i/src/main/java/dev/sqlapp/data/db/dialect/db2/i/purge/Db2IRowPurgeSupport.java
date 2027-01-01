/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.purge;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.purge.Db2HostRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on Db2 for i 7.4 to 7.6. Basic plan/apply, approval checks and
 * rollback are verified on IBM i 7.5 with journaled regular tables; other
 * releases and advanced scenarios remain unverified on a server.
 * <p>
 * A batch is {@code DELETE FROM s.t WHERE <predicate> FETCH FIRST ? ROWS ONLY}
 * ({@code db2i-delete-fetch-first}), see {@link Db2HostRowPurgeSupport}; the
 * searched delete of Db2 for i takes a fetch clause with an expression as its
 * row count. SQL tables ({@code TABLE_TYPE 'T'}) are purged, whether
 * partitioned or not; a distributed (DB2 Multisystem) table and a table with a
 * system period, whose deleted rows move to its history table, are
 * {@code UNSUPPORTED}. The rows are deleted under commitment control, so the
 * table must be journaled: otherwise the first batch fails with SQL7008.
 * </p>
 * <p>
 * Only binary radix indexes count as range indexes; encoded vector indexes do
 * not. Disabled foreign keys are left out. The metadata of every table is read
 * with four {@code QSYS2} catalog queries for each 300 tables.
 * </p>
 * <p>
 * SQLCODE -913 (SQLSTATE 57033, row or object in use) is a lock timeout and
 * -911 a deadlock. A query timeout of IBM Toolbox for Java (jt400) is enforced
 * by the query governor from the estimated time unless the connection property
 * {@code query timeout mechanism=cancel} is set; SQLCODE -666 of the governor is
 * classified as a statement timeout. Privileges are not checked in advance.
 * </p>
 */
public class Db2IRowPurgeSupport extends Db2HostRowPurgeSupport {

	/** The batch strategy of Db2 for i. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("db2i-delete-fetch-first",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	public Db2IRowPurgeSupport(Dialect dialect) {
		super(dialect);
	}

	private record Found(String type, String partitioning, boolean systemPeriod, TableIdentity identity) {
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Found> found = new HashMap<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, Set<String>> triggers = new HashMap<>();
		for (int from = 0; from < tables.size(); from += CHUNK) {
			List<Table> chunk = tables.subList(from, Math.min(tables.size(), from + CHUNK));
			query(connection, "SELECT t.TABLE_SCHEMA, t.TABLE_NAME, t.TABLE_TYPE, t.PARTITION_TABLE, "
					+ "CASE WHEN p.TABLE_NAME IS NULL THEN 0 ELSE 1 END "
					+ "FROM QSYS2.SYSTABLES t LEFT JOIN QSYS2.SYSPERIODS p ON p.TABLE_SCHEMA = t.TABLE_SCHEMA "
					+ "AND p.TABLE_NAME = t.TABLE_NAME AND p.PERIOD_TYPE = 'S' WHERE "
					+ names("t.TABLE_SCHEMA", "t.TABLE_NAME", chunk.size()), chunk,
					rs -> found.put(key(rs.getString(1), rs.getString(2)),
							new Found(trim(rs.getString(3)), trim(rs.getString(4)), rs.getInt(5) == 1,
									Db2IMaintenanceSessionSupport.identity(rs.getString(1), rs.getString(2)))));
			// binary radix indexes; IS_UNIQUE has other values for encoded vector indexes
			query(connection,
					"SELECT TABLE_SCHEMA, TABLE_NAME, INDEX_NAME FROM QSYS2.SYSINDEXES WHERE IS_UNIQUE IN ('D', 'U', 'V') "
							+ "AND " + names("TABLE_SCHEMA", "TABLE_NAME", chunk.size()),
					chunk, rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
							.add(trim(rs.getString(3))));
			query(connection,
					"SELECT p.TABLE_SCHEMA, p.TABLE_NAME, r.CONSTRAINT_NAME, c.TABLE_SCHEMA, c.TABLE_NAME, r.DELETE_RULE "
							+ "FROM QSYS2.SYSREFCST r JOIN QSYS2.SYSCST c ON c.CONSTRAINT_SCHEMA = r.CONSTRAINT_SCHEMA "
							+ "AND c.CONSTRAINT_NAME = r.CONSTRAINT_NAME "
							+ "JOIN QSYS2.SYSCST p ON p.CONSTRAINT_SCHEMA = r.UNIQUE_CONSTRAINT_SCHEMA "
							+ "AND p.CONSTRAINT_NAME = r.UNIQUE_CONSTRAINT_NAME WHERE c.ENABLED <> 'NO' AND "
							+ names("p.TABLE_SCHEMA", "p.TABLE_NAME", chunk.size()),
					chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(trim(rs.getString(3)));
						fk.setSchemaName(trim(rs.getString(4)));
						fk.setTableName(trim(rs.getString(5)));
						fk.setDeleteRule(deleteRule(rs.getString(6)));
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
					});
			// SQL triggers and external (ADDPFTRG) triggers; MULTI is a trigger of several events
			query(connection,
					"SELECT EVENT_OBJECT_SCHEMA, EVENT_OBJECT_TABLE, TRIGGER_NAME FROM QSYS2.SYSTRIGGERS "
							+ "WHERE (EVENT_MANIPULATION = 'DELETE' OR EVENT_MANIPULATION = 'MULTI' "
							+ "AND EVENTDELETE IN ('Y', 'YES')) AND "
							+ names("EVENT_OBJECT_SCHEMA", "EVENT_OBJECT_TABLE", chunk.size()),
					chunk,
					rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new LinkedHashSet<>())
							.add(trim(rs.getString(3))));
		}
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			Found row = found.get(key);
			if (row == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			RowPurgeTableMetadata.Kind kind = kind(row.type(), row.partitioning(), row.systemPeriod(), issues);
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : STRATEGY,
					rangeIndexes(table, indexes.getOrDefault(key, Set.of())), incoming.getOrDefault(key, List.of()),
					List.copyOf(triggers.getOrDefault(key, Set.of())), issues);
			result.add(new Inspection(metadata, row.identity()));
		}
		return result;
	}

	/**
	 * @param type         {@code SYSTABLES.TABLE_TYPE}
	 * @param partitioning {@code SYSTABLES.PARTITION_TABLE}: {@code NO},
	 *                     {@code DISTRIBUTED} or the kind of partitioning
	 * @param systemPeriod whether the table has a system period
	 * @param issues       diagnostics to add to
	 * @return the kind of the table
	 */
	static RowPurgeTableMetadata.Kind kind(String type, String partitioning, boolean systemPeriod,
			List<RowPurgePlanIssue> issues) {
		String reason = null;
		if (!"T".equals(type)) {
			reason = "a table of type " + type + "; only SQL tables (type T) are purged";
		} else if ("DISTRIBUTED".equals(partitioning)) {
			reason = "a distributed (DB2 Multisystem) table";
		} else if (systemPeriod) {
			reason = "a system-period temporal table, whose deleted rows move to its history table; "
					+ "purge the history table instead";
		}
		if (reason != null) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from " + reason));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return partitioning == null || partitioning.isEmpty() || "NO".equals(partitioning)
				? RowPurgeTableMetadata.Kind.REGULAR
				: RowPurgeTableMetadata.Kind.PARTITIONED;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return Db2IMaintenanceSessionSupport.table(connection, schemaName, tableName);
	}

	/**
	 * SQLCODE -913 or SQLSTATE 57033 is a lock timeout, -911 or 40001 a deadlock,
	 * and -666 or 57005, the query governor, a statement timeout.
	 */
	@Override
	protected FailureKind platformFailure(SQLException e) {
		int code = e.getErrorCode();
		String state = e.getSQLState();
		if (code == -913 || "57033".equals(state)) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == -911 || "40001".equals(state)) {
			return FailureKind.DEADLOCK;
		}
		if (code == -666 || "57005".equals(state)) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return null;
	}
}
