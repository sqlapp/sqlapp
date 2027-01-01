/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.maintenance;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.PausedRebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance on Db2 LUW 11.5 and later.
 * <p>
 * The numbers are those of {@code REORGCHK}: {@code SYSPROC.REORGCHK_IX_STATS}
 * computes them from the catalog statistics, so an index without statistics is
 * not measured. See {@link #fragmentation} for how they become one percentage.
 * </p>
 * <p>
 * {@code REORGANIZE} is {@code REORG INDEX ... CLEANUP ALL} of one index. A
 * rebuild is {@code REORG INDEXES ALL}, because Db2 rebuilds all indexes of a
 * table, or all partitioned indexes of a data partition, together; only a
 * nonpartitioned index of a partitioned table is rebuilt alone. The statistics
 * of the changed indexes are collected after the operations of a table: without
 * that, the next plan would see the numbers from before them.
 * </p>
 * <p>
 * Each call of {@link #measure} reads the tables, the indexes and the
 * {@code REORGCHK} numbers in one statement each. The instance remembers the
 * index schema and data partition of what it measured, which the statements
 * need, and so belongs to one plan or apply.
 * </p>
 */
public class Db2IndexMaintenanceSupport implements IndexMaintenanceSupport {

	/** What a statement needs besides the measurement. */
	record Target(String indexSchema, boolean partitionedTable, String dataPartition) {
	}

	/** An index or index partition of the catalog. */
	private record CatalogIndex(TableIdentity table, String name, int id, IndexKind kind, int partitionNumber,
			int partitionCount, Target target) {
	}

	/** The numbers of {@code REORGCHK} for an index or index partition. */
	record Numbers(long leafPages, int spaceUsed, boolean sparse, int deletedRids, int emptyLeafs) {
	}

	private final Map<String, Target> targets = new HashMap<>();

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		return environment(connection.getMetaData().getDatabaseMajorVersion());
	}

	static IndexEnvironment environment(int majorVersion) {
		return new IndexEnvironment("Db2", majorVersion, true, true, true, false, false, true, false);
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		List<TableIdentity> tables = new ArrayList<>();
		// Db2 reserves the schema names that begin with SYS
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT TRIM(TABSCHEMA), TABNAME, TBSPACEID, TABLEID, CREATE_TIME FROM SYSCAT.TABLES "
						+ "WHERE TYPE = 'T' AND TABSCHEMA NOT LIKE 'SYS%' ORDER BY TABSCHEMA, TABNAME");
				ResultSet rs = ps.executeQuery()) {
			while (rs.next()) {
				String schema = rs.getString(1);
				String table = rs.getString(2);
				int tableSpace = rs.getInt(3);
				int id = rs.getInt(4);
				// the identity of Db2PartitionApplySupport#resolveTable, which the run lock uses
				tables.add(new TableIdentity(
						tableSpace > 0 && id > 0 ? Db2PartitionApplySupport.encodeTableId(tableSpace, id)
								: Db2PartitionApplySupport.hashParentId(schema, table, rs.getTimestamp(5)),
						schema, table));
			}
		}
		return tables;
	}

	@Override
	public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException {
		Set<Long> ids = new HashSet<>(tableIds);
		Map<List<String>, TableIdentity> tables = new HashMap<>();
		for (TableIdentity table : tables(connection)) {
			if (ids.contains(table.id())) {
				tables.put(List.of(table.schemaName(), table.tableName()), table);
			}
		}
		if (tables.isEmpty()) {
			return List.of();
		}
		TableIdentity only = tables.size() == 1 ? tables.values().iterator().next() : null;
		List<CatalogIndex> indexes = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT TRIM(i.TABSCHEMA), i.TABNAME, TRIM(i.INDSCHEMA), i.INDNAME, i.IID, i.INDEXTYPE, i.IESCHEMA, "
						+ "t.TABLEORG, t.CLUSTERED, p.DATAPARTITIONID, d.DATAPARTITIONNAME, "
						+ "COUNT(*) OVER (PARTITION BY i.INDSCHEMA, i.INDNAME), "
						+ "CASE WHEN EXISTS (SELECT 1 FROM SYSCAT.DATAPARTITIONEXPRESSION e WHERE e.TABSCHEMA = i.TABSCHEMA "
						+ "AND e.TABNAME = i.TABNAME) THEN 1 ELSE 0 END FROM SYSCAT.INDEXES i "
						+ "JOIN SYSCAT.TABLES t ON t.TABSCHEMA = i.TABSCHEMA AND t.TABNAME = i.TABNAME AND t.TYPE = 'T' "
						+ "LEFT JOIN SYSCAT.INDEXPARTITIONS p ON p.INDSCHEMA = i.INDSCHEMA AND p.INDNAME = i.INDNAME "
						+ "LEFT JOIN SYSCAT.DATAPARTITIONS d ON d.TABSCHEMA = i.TABSCHEMA AND d.TABNAME = i.TABNAME "
						+ "AND d.DATAPARTITIONID = p.DATAPARTITIONID WHERE i.TABSCHEMA NOT LIKE 'SYS%' "
						+ (only == null ? "" : "AND i.TABSCHEMA = ? AND i.TABNAME = ? ")
						+ "ORDER BY i.TABSCHEMA, i.TABNAME, i.IID, p.DATAPARTITIONID")) {
			if (only != null) {
				ps.setString(1, only.schemaName());
				ps.setString(2, only.tableName());
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					TableIdentity table = tables.get(List.of(rs.getString(1), rs.getString(2)));
					if (table != null) {
						// the ID of a data partition, unlike its position, stays when others are detached
						indexes.add(new CatalogIndex(table, rs.getString(4), rs.getInt(5),
								kind(rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9)),
								rs.getInt(10) + 1, rs.getInt(12),
								new Target(rs.getString(3), rs.getInt(13) != 0, rs.getString(11))));
					}
				}
			}
		}
		if (indexes.isEmpty()) {
			// the procedure fails for a table without indexes (SQL2306N)
			return List.of();
		}
		Map<List<String>, Numbers> numbers = numbers(connection, only);
		List<IndexMeasurement> result = new ArrayList<>();
		for (CatalogIndex index : indexes) {
			result.add(measurement(index, numbers));
		}
		return result;
	}

	private IndexMeasurement measurement(CatalogIndex index, Map<List<String>, Numbers> numbers) {
		TableIdentity table = index.table();
		String partition = index.target().dataPartition();
		targets.put(key(table.id(), index.id(), index.partitionNumber()), index.target());
		Numbers n = numbers.get(List.of(index.target().indexSchema(), index.name(), partition == null ? "" : partition));
		boolean measured = n != null && n.leafPages() >= 0;
		return new IndexMeasurement(table.schemaName(), table.tableName(), table.id(), index.name(), index.id(),
				index.kind(), index.partitionNumber(), index.partitionCount(), measured,
				measured ? fragmentation(n) : 0,
				measured ? n.leafPages() : 0, measured && n.spaceUsed() >= 0 ? Math.min(100d, n.spaceUsed()) : null, 1,
				false, false, true, false, false, false, null, null);
	}

	/**
	 * The kind of an index by {@code INDEXTYPE}. The indexes of multidimensional and
	 * insert time clustering tables are not maintained, because Db2 rebuilds them
	 * only without write access and never for a single index.
	 */
	static IndexKind kind(String indexType, String extensionSchema, String tableOrganization, String clustered) {
		if ("C".equals(tableOrganization)) {
			return IndexKind.COLUMNSTORE;
		}
		String type = indexType == null ? "" : indexType.trim();
		if (type.startsWith("X")) {
			return IndexKind.XML;
		}
		if ("Y".equals(clustered) || extensionSchema != null && !extensionSchema.isBlank()) {
			return IndexKind.OTHER;
		}
		return switch (type) {
		case "REG" -> IndexKind.NONCLUSTERED;
		case "CLUS" -> IndexKind.CLUSTERED;
		default -> IndexKind.OTHER;
		};
	}

	/**
	 * The percentage that the thresholds of a policy compare: the largest of
	 * <ul>
	 * <li>F7, the percent of row identifiers that are marked deleted,</li>
	 * <li>F8, the percent of leaf pages that are empty, and</li>
	 * <li>the unused percent of the leaf pages (100 - F5), only when
	 * {@code REORGCHK} marks F5, that is, when less than half of the space, or less
	 * than {@code PCTFREE} leaves, is used. Above that the free space is normal for
	 * an index that grows by page splits.</li>
	 * </ul>
	 * {@code CLEANUP} brings F7 and F8 to 0, a rebuild all three.
	 */
	static double fragmentation(Numbers n) {
		double unused = n.sparse() && n.spaceUsed() >= 0 ? 100d - Math.min(100, n.spaceUsed()) : 0;
		return Math.max(unused, Math.max(Math.max(0, n.deletedRids()), Math.max(0, n.emptyLeafs())));
	}

	/** Reads the {@code REORGCHK} numbers by index schema, index and data partition. */
	private static Map<List<String>, Numbers> numbers(Connection connection, TableIdentity only) throws SQLException {
		Map<List<String>, Numbers> result = new HashMap<>();
		try (CallableStatement cs = connection.prepareCall("CALL SYSPROC.REORGCHK_IX_STATS(?, ?)")) {
			String[] scope = scope(only);
			cs.setString(1, scope[0]);
			cs.setString(2, scope[1]);
			execute(cs);
			try (ResultSet rs = cs.getResultSet()) {
				while (rs.next()) {
					String partition = rs.getString("DATAPARTITIONNAME");
					// one character for each of F4 to F8
					String marks = rs.getString("REORG");
					result.put(
							List.of(rs.getString("INDEX_SCHEMA").trim(), rs.getString("INDEX_NAME"),
									partition == null ? "" : partition.trim()),
							new Numbers(rs.getLong("NLEAF"), rs.getInt("F5"),
									marks != null && marks.length() > 1 && marks.charAt(1) == '*', rs.getInt("F7"),
									rs.getInt("F8")));
				}
			}
		}
		return result;
	}

	private static void execute(CallableStatement cs) throws SQLException {
		try {
			cs.execute();
		} catch (SQLException e) {
			if (e.getErrorCode() == -552) {
				throw new SQLException("SYSPROC.REORGCHK_IX_STATS creates the table space SYSTOOLSTMPSPACE when it is"
						+ " first used in a database, which this user may not do: a user with DBADM must plan index"
						+ " maintenance once, or run CALL SYSPROC.REORGCHK_IX_STATS('T', 'USER'): " + e.getMessage(),
						e.getSQLState(), e.getErrorCode(), e);
			}
			throw e;
		}
	}

	/**
	 * The scope and criteria of the call. The procedure does not understand quotation
	 * marks inside a name, so such a table is read with its schema or with all tables.
	 */
	static String[] scope(TableIdentity only) {
		if (only == null || only.schemaName().contains("\"")) {
			return new String[] { "T", "ALL" };
		}
		return only.tableName().contains("\"") ? new String[] { "S", quote(only.schemaName()) }
				: new String[] { "T", quote(only.schemaName()) + "." + quote(only.tableName()) };
	}

	@Override
	public String readPermissionProblem(Connection connection) {
		// the catalog and REORGCHK_IX_STATS are public by default; the call names a missing privilege
		return null;
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) {
		// the server decides: authority can come from an operating system group of the instance
		return null;
	}

	@Override
	public String reorganize(IndexMeasurement m) {
		Target target = target(m);
		return adminCmd("REORG INDEX " + quote(target.indexSchema()) + "." + quote(m.indexName()) + " FOR TABLE "
				+ table(m) + " ALLOW WRITE ACCESS CLEANUP ALL" + onPartition(target));
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		IndexMeasurement m = item.measurement();
		Target target = target(m);
		return adminCmd((rebuiltAlone(target) ? "REORG INDEX " + quote(target.indexSchema()) + "." + quote(m.indexName())
				: "REORG INDEXES ALL") + " FOR TABLE " + table(m) + " ALLOW " + (item.online() ? "WRITE" : "NO")
				+ " ACCESS" + onPartition(target));
	}

	/** Collects the statistics that the next measurement reads. */
	@Override
	public String afterOperations(TableIdentity table, List<IndexPlanItem> applied) {
		Set<String> names = new TreeSet<>();
		for (IndexPlanItem item : applied) {
			Target target = target(item.measurement());
			if (item.action() == IndexPlanItem.Action.REBUILD && !rebuiltAlone(target)) {
				names = Set.of("ALL");
				break;
			}
			names.add(quote(target.indexSchema()) + "." + quote(item.measurement().indexName()));
		}
		return adminCmd("RUNSTATS ON TABLE " + quote(table.schemaName()) + "." + quote(table.tableName())
				+ " FOR SAMPLED DETAILED INDEXES " + String.join(", ", names) + " ALLOW WRITE ACCESS");
	}

	private static boolean rebuiltAlone(Target target) {
		return target.partitionedTable() && target.dataPartition() == null;
	}

	private static String onPartition(Target target) {
		return target.dataPartition() == null ? "" : " ON DATA PARTITION " + quote(target.dataPartition());
	}

	private static String table(IndexMeasurement m) {
		return quote(m.schemaName()) + "." + quote(m.tableName());
	}

	private Target target(IndexMeasurement m) {
		Target target = targets.get(key(m.tableId(), m.indexId(), m.partitionNumber()));
		if (target == null) {
			throw new IllegalStateException(m.key() + " was not measured by this instance");
		}
		return target;
	}

	private static String key(long tableId, int indexId, int partitionNumber) {
		return tableId + "/" + indexId + "/" + partitionNumber;
	}

	static String adminCmd(String command) {
		return "CALL SYSPROC.ADMIN_CMD('" + command.replace("'", "''") + "')";
	}

	static String quote(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("Db2 has no resumable rebuild");
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("Db2 has no resumable rebuild");
	}

	@Override
	public PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}
}
