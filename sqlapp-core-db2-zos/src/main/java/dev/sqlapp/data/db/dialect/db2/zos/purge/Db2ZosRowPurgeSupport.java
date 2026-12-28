/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos.purge;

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
 * Row purge on Db2 for z/OS 12 (function level 500) and 13, from the
 * documentation; not verified against a server.
 * <p>
 * A batch is {@code DELETE FROM s.t WHERE <predicate> FETCH FIRST ? ROWS ONLY}
 * ({@code db2zos-delete-fetch-first}), see {@link Db2HostRowPurgeSupport}. Db2
 * 12 documents the fetch clause of a searched delete at function level 500;
 * it is refused for a created temporary table, an accelerator-only table and a
 * view with an instead-of trigger. Regular tables ({@code TYPE 'T'}), history
 * tables ({@code 'H'}) and archive tables ({@code 'R'}) are purged, whether
 * partitioned or not; a system-period temporal table, whose deleted rows move
 * to its history table, and an archive-enabled table, whose deleted rows can
 * move to its archive table, are {@code UNSUPPORTED}: purge their history or
 * archive table instead.
 * </p>
 * <p>
 * Only B-tree indexes on columns count as range indexes: index on expression
 * and XML indexes ({@code IX_EXTENSION_TYPE} not blank) do not. Informational
 * foreign keys ({@code ENFORCED 'N'}) are not checked by Db2 and are left out.
 * The metadata of every table is read with four {@code SYSIBM} catalog queries
 * for each 300 tables.
 * </p>
 * <p>
 * SQLCODE -911 and -913 are a lock timeout with reason code {@code 00C9008E}
 * and a deadlock with {@code 00C90088}. {@code lockTimeout} is applied on Db2 13
 * only, see {@link Db2ZosMaintenanceSessionSupport}. Privileges are not checked
 * in advance.
 * </p>
 */
public class Db2ZosRowPurgeSupport extends Db2HostRowPurgeSupport {

	/** The batch strategy of Db2 for z/OS. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("db2zos-delete-fetch-first",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	private static final String REASON_TIMEOUT = "00C9008E";
	private static final String REASON_DEADLOCK = "00C90088";

	public Db2ZosRowPurgeSupport(Dialect dialect) {
		super(dialect);
	}

	private record Found(String type, String history, String archive, boolean partitioned, TableIdentity identity) {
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
			query(connection,
					"SELECT CREATOR, NAME, TYPE, VERSIONING_TABLE, ARCHIVING_TABLE, PARTKEYCOLNUM, DBID, OBID, "
							+ "CREATEDTS FROM SYSIBM.SYSTABLES WHERE " + names("CREATOR", "NAME", chunk.size()),
					chunk,
					rs -> found.put(key(rs.getString(1), rs.getString(2)),
							new Found(trim(rs.getString(3)), trim(rs.getString(4)), trim(rs.getString(5)),
									rs.getInt(6) > 0, Db2ZosMaintenanceSessionSupport.identity(rs.getString(1),
											rs.getString(2), rs.getInt(7), rs.getInt(8), rs.getObject(9)))));
			query(connection,
					"SELECT TBCREATOR, TBNAME, NAME FROM SYSIBM.SYSINDEXES WHERE IX_EXTENSION_TYPE = ' ' AND "
							+ names("TBCREATOR", "TBNAME", chunk.size()),
					chunk, rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
							.add(trim(rs.getString(3))));
			query(connection,
					"SELECT REFTBCREATOR, REFTBNAME, RELNAME, CREATOR, TBNAME, DELETERULE FROM SYSIBM.SYSRELS "
							+ "WHERE ENFORCED <> 'N' AND " + names("REFTBCREATOR", "REFTBNAME", chunk.size()),
					chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(trim(rs.getString(3)));
						fk.setSchemaName(trim(rs.getString(4)));
						fk.setTableName(trim(rs.getString(5)));
						fk.setDeleteRule(deleteRule(rs.getString(6)));
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
					});
			// a trigger can have several versions; ACTIVE is blank before Db2 12
			query(connection,
					"SELECT TBOWNER, TBNAME, NAME FROM SYSIBM.SYSTRIGGERS WHERE TRIGEVENT = 'D' "
							+ "AND ACTIVE IN ('Y', ' ') AND " + names("TBOWNER", "TBNAME", chunk.size()),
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
			RowPurgeTableMetadata.Kind kind = kind(row.type(), row.history(), row.archive(), row.partitioned(),
					issues);
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : STRATEGY,
					rangeIndexes(table, indexes.getOrDefault(key, Set.of())), incoming.getOrDefault(key, List.of()),
					List.copyOf(triggers.getOrDefault(key, Set.of())), issues);
			result.add(new Inspection(metadata, row.identity()));
		}
		return result;
	}

	/**
	 * @param type        {@code SYSTABLES.TYPE}
	 * @param history     {@code VERSIONING_TABLE}, blank when not versioned
	 * @param archive     {@code ARCHIVING_TABLE}, blank when not archive-enabled
	 * @param partitioned whether the table is partitioned by its key
	 * @param issues      diagnostics to add to
	 * @return the kind of the table
	 */
	static RowPurgeTableMetadata.Kind kind(String type, String history, String archive, boolean partitioned,
			List<RowPurgePlanIssue> issues) {
		String reason = null;
		if (!"T".equals(type) && !"H".equals(type) && !"R".equals(type)) {
			reason = "a table of type " + type + "; only regular, history and archive tables (types T, H and R) "
					+ "are purged";
		} else if (history != null && !history.isEmpty()) {
			reason = "a system-period temporal table, whose deleted rows move to its history table " + history
					+ "; purge the history table instead";
		} else if (archive != null && !archive.isEmpty()) {
			reason = "an archive-enabled table, whose deleted rows move to its archive table " + archive
					+ " when SYSIBMADM.MOVE_TO_ARCHIVE is set; purge the archive table instead";
		}
		if (reason != null) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from " + reason));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return partitioned ? RowPurgeTableMetadata.Kind.PARTITIONED : RowPurgeTableMetadata.Kind.REGULAR;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return Db2ZosMaintenanceSessionSupport.table(connection, schemaName, tableName);
	}

	/**
	 * SQLCODE -911 (SQLSTATE 40001, rolled back) and -913 (57033): the reason
	 * code in the message tells a timeout from a deadlock; without it, -911 is
	 * taken as a deadlock and -913 as a timeout.
	 */
	@Override
	protected FailureKind platformFailure(SQLException e) {
		int code = e.getErrorCode();
		String state = e.getSQLState();
		boolean rolledBack = code == -911 || code == 0 && "40001".equals(state);
		boolean notRolledBack = code == -913 || code == 0 && "57033".equals(state);
		if (!rolledBack && !notRolledBack) {
			return null;
		}
		String message = e.getMessage() == null ? "" : e.getMessage().toUpperCase(java.util.Locale.ROOT);
		if (message.contains(REASON_TIMEOUT)) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (message.contains(REASON_DEADLOCK)) {
			return FailureKind.DEADLOCK;
		}
		return rolledBack ? FailureKind.DEADLOCK : FailureKind.LOCK_TIMEOUT;
	}
}
