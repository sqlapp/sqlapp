/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.maintenance;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.PausedRebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance on Oracle 12.2 (18c dialect) and later.
 * <p>
 * Oracle has no fragmentation number that can be read for many indexes without
 * blocking them: {@code ANALYZE INDEX ... VALIDATE STRUCTURE} locks the table. The
 * space that the entries need is therefore estimated from the optimizer
 * statistics and compared with the leaf blocks; see {@link Size}. An index whose
 * size cannot be estimated, because it is compressed, belongs to an
 * index-organized table, or has no or locked statistics, is not measured.
 * </p>
 * <p>
 * {@code REORGANIZE} is {@code COALESCE}, and a rebuild is
 * {@code REBUILD ONLINE}, which needs an edition with online index builds. Each
 * partition and subpartition is maintained by itself. A rebuild refreshes the
 * statistics of the index; after {@code COALESCE} they are gathered.
 * </p>
 * <p>
 * Each call of {@link #measure} runs three set-based statements. The instance
 * remembers the owner and partition names of what it measured, which the
 * statements need, and so belongs to one plan or apply.
 * </p>
 */
public class OracleIndexMaintenanceSupport implements IndexMaintenanceSupport {

	/** What a statement needs besides the measurement. */
	private record Target(String owner, String partition, boolean subpartition) {
	}

	/** An index of the catalog, with what its partitions share. */
	private record CatalogIndex(TableIdentity table, String owner, String name, int id, IndexKind kind,
			boolean estimable, double entryLength, boolean disabled) {
	}

	/**
	 * The space of an index or index partition.
	 *
	 * @param rows         entries, or -1 without statistics
	 * @param leafBlocks   leaf blocks with entries, or -1 without statistics
	 * @param entryLength  average bytes of an entry with its overhead
	 * @param blockSize    block size
	 * @param initialSlots {@code INITRANS}
	 * @param pctFree      {@code PCTFREE}
	 */
	record Size(long rows, long leafBlocks, double entryLength, int blockSize, int initialSlots, int pctFree) {

		/** Bytes of a leaf block without space for entries, besides the transaction slots. */
		private static final int BLOCK_OVERHEAD = 145;
		private static final int SLOT = 24;

		boolean known() {
			return rows >= 0 && leafBlocks >= 0;
		}

		/** @return the percent of the leaf blocks that the entries use, up to 100 */
		double density() {
			if (leafBlocks == 0) {
				return 100;
			}
			double space = (double) leafBlocks * (blockSize - BLOCK_OVERHEAD - SLOT * initialSlots);
			return Math.min(100, 100 * rows * entryLength / space);
		}

		/**
		 * The percent of the leaf blocks that a rebuild would save, or 0 when that is
		 * less than half of them. An index with random keys stays about 70 percent full
		 * because its blocks split. Rebuilding it saves space only until they split
		 * again, and {@code COALESCE} cannot merge such blocks.
		 */
		double fragmentation() {
			double saved = 100 - 100 * density() / Math.max(1, 100 - pctFree);
			return saved >= 50 ? saved : 0;
		}
	}

	private final Map<String, Target> targets = new HashMap<>();

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT VALUE FROM V$OPTION WHERE PARAMETER = 'Online Index Build'")) {
			return environment(connection.getMetaData().getDatabaseMajorVersion(),
					rs.next() && "TRUE".equalsIgnoreCase(rs.getString(1)));
		}
	}

	static IndexEnvironment environment(int majorVersion, boolean online) {
		return new IndexEnvironment("Oracle", majorVersion, online, true, online, false, false, true, false);
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return userTables(connection);
	}

	/** The user tables, without the overflow and mapping tables of index-organized tables. */
	static List<TableIdentity> userTables(Connection connection) throws SQLException {
		List<TableIdentity> tables = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT o.OBJECT_ID, t.OWNER, t.TABLE_NAME FROM ALL_TABLES t JOIN ALL_USERS u ON u.USERNAME = t.OWNER "
						+ "JOIN ALL_OBJECTS o ON o.OWNER = t.OWNER AND o.OBJECT_NAME = t.TABLE_NAME "
						+ "AND o.OBJECT_TYPE = 'TABLE' WHERE u.ORACLE_MAINTAINED = 'N' AND t.TEMPORARY = 'N' "
						+ "AND t.DROPPED = 'NO' AND t.SECONDARY = 'N' AND (t.IOT_TYPE IS NULL OR t.IOT_TYPE = 'IOT') "
						+ "ORDER BY t.OWNER, t.TABLE_NAME");
				ResultSet rs = ps.executeQuery()) {
			while (rs.next()) {
				tables.add(new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)));
			}
		}
		return tables;
	}

	/**
	 * The average length of the key. {@code AVG_COL_LEN} includes the length byte and
	 * counts a {@code NULL} as one byte; a row whose key is {@code NULL} has no entry.
	 * {@code AVG_COL_LEN} is rounded up, so the estimate errs towards a full index.
	 */
	private static final String KEY_LENGTH = "(SELECT CASE WHEN COUNT(c.AVG_COL_LEN) = COUNT(*) THEN "
			+ "CASE WHEN COUNT(*) = 1 AND MAX(c.NUM_NULLS) > 0 AND MAX(t.NUM_ROWS) > MAX(c.NUM_NULLS) "
			+ "THEN MAX(c.AVG_COL_LEN * t.NUM_ROWS - c.NUM_NULLS) / (MAX(t.NUM_ROWS) - MAX(c.NUM_NULLS)) "
			+ "ELSE SUM(c.AVG_COL_LEN) END END FROM ALL_IND_COLUMNS ic JOIN ALL_TAB_COLS c ON c.OWNER = ic.TABLE_OWNER "
			+ "AND c.TABLE_NAME = ic.TABLE_NAME AND c.COLUMN_NAME = ic.COLUMN_NAME "
			+ "WHERE ic.INDEX_OWNER = i.OWNER AND ic.INDEX_NAME = i.INDEX_NAME)";

	private static final String FILTER = " AND i.TABLE_OWNER = ? AND i.TABLE_NAME = ? ";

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
		Map<List<String>, List<Object[]>> partitions = partitions(connection, only);
		List<IndexMeasurement> result = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT i.TABLE_OWNER, i.TABLE_NAME, i.OWNER, i.INDEX_NAME, o.OBJECT_ID, i.INDEX_TYPE, i.UNIQUENESS, "
						+ "i.COMPRESSION, i.STATUS, i.FUNCIDX_STATUS, t.PARTITIONED, t.IOT_TYPE, p.LOCALITY, "
						+ "NVL(i.NUM_ROWS, -1), NVL(i.LEAF_BLOCKS, -1), NVL(ts.BLOCK_SIZE, 8192), NVL(i.INI_TRANS, 2), "
						+ "NVL(i.PCT_FREE, 10), s.STATTYPE_LOCKED, i.PARTITIONED, NVL(" + KEY_LENGTH + ", -1) "
						+ "FROM ALL_INDEXES i JOIN ALL_TABLES t ON t.OWNER = i.TABLE_OWNER AND t.TABLE_NAME = i.TABLE_NAME "
						+ "JOIN ALL_USERS u ON u.USERNAME = i.TABLE_OWNER AND u.ORACLE_MAINTAINED = 'N' "
						+ "JOIN ALL_OBJECTS o ON o.OWNER = i.OWNER AND o.OBJECT_NAME = i.INDEX_NAME "
						+ "AND o.OBJECT_TYPE = 'INDEX' "
						+ "LEFT JOIN ALL_PART_INDEXES p ON p.OWNER = i.OWNER AND p.INDEX_NAME = i.INDEX_NAME "
						+ "LEFT JOIN USER_TABLESPACES ts ON ts.TABLESPACE_NAME = i.TABLESPACE_NAME "
						+ "LEFT JOIN ALL_IND_STATISTICS s ON s.OWNER = i.OWNER AND s.INDEX_NAME = i.INDEX_NAME "
						+ "AND s.OBJECT_TYPE = 'INDEX' WHERE i.INDEX_TYPE <> 'LOB'" + (only == null ? " " : FILTER)
						+ "ORDER BY i.TABLE_OWNER, i.TABLE_NAME, i.INDEX_NAME, i.OWNER")) {
			bind(ps, only);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					TableIdentity table = tables.get(List.of(rs.getString(1), rs.getString(2)));
					if (table != null) {
						add(rs, table, partitions, result);
					}
				}
			}
		}
		return result;
	}

	private void add(ResultSet rs, TableIdentity table, Map<List<String>, List<Object[]>> partitions,
			List<IndexMeasurement> result) throws SQLException {
		String owner = rs.getString(3);
		String name = rs.getString(4);
		double keyLength = rs.getDouble(21);
		// the ROWID of a global index on a partitioned table names the partition too
		boolean globalIndex = "YES".equals(rs.getString(11)) && !"LOCAL".equals(rs.getString(13));
		CatalogIndex index = new CatalogIndex(table, owner, name, rs.getInt(5), kind(rs.getString(6)),
				keyLength >= 0 && rs.getString(12) == null,
				entryLength(keyLength, "UNIQUE".equals(rs.getString(7)), globalIndex),
				"UNUSABLE".equals(rs.getString(9)) || "DISABLED".equals(rs.getString(10)));
		if (!"YES".equals(rs.getString(20))) {
			Size size = new Size(rs.getLong(14), rs.getLong(15), index.entryLength(), rs.getInt(16), rs.getInt(17),
					rs.getInt(18));
			result.add(measurement(index, new Target(owner, null, false), 1, 1, index.disabled(),
					rs.getString(8), rs.getString(19), size));
			return;
		}
		List<Object[]> parts = partitions.getOrDefault(List.of(owner, name), List.of());
		for (Object[] p : parts) {
			Size size = new Size((long) p[5], (long) p[6], index.entryLength(), (int) p[7], (int) p[8], (int) p[9]);
			result.add(measurement(index, new Target(owner, (String) p[0], (boolean) p[1]), (int) p[2], parts.size(),
					index.disabled() || "UNUSABLE".equals(p[3]), (String) p[4], (String) p[10], size));
		}
	}

	private IndexMeasurement measurement(CatalogIndex index, Target target, int partitionNumber, int partitionCount,
			boolean disabled, String compression, String locked, Size size) {
		TableIdentity table = index.table();
		targets.put(key(table.id(), index.id(), partitionNumber), target);
		boolean measured = index.estimable() && size.known() && locked == null
				&& (compression == null || "DISABLED".equals(compression));
		return new IndexMeasurement(table.schemaName(), table.tableName(), table.id(), index.name(), index.id(),
				index.kind(), partitionNumber, partitionCount, measured, measured ? size.fragmentation() : 0,
				measured ? size.leafBlocks() : 0, measured ? size.density() : null, 1, disabled, false, true, false,
				false, false, null, null);
	}

	/**
	 * The index partitions without subpartitions and the subpartitions, by index.
	 * The number of each is its object ID, which, unlike its position, stays when
	 * other partitions are dropped.
	 */
	private static Map<List<String>, List<Object[]>> partitions(Connection connection, TableIdentity only)
			throws SQLException {
		Map<List<String>, List<Object[]>> result = new HashMap<>();
		String filter = only == null ? " " : FILTER;
		try (PreparedStatement ps = connection.prepareStatement("SELECT x.*, o.OBJECT_ID, NVL(ts.BLOCK_SIZE, 8192) BLOCK_SIZE, "
				+ "s.STATTYPE_LOCKED FROM (" + level("PARTITION", "0", " AND p.COMPOSITE = 'NO'" + filter) + "UNION ALL "
				+ level("SUBPARTITION", "p.PARTITION_POSITION", filter) + ") x "
				+ "JOIN ALL_OBJECTS o ON o.OWNER = x.INDEX_OWNER AND o.OBJECT_NAME = x.INDEX_NAME "
				+ "AND o.SUBOBJECT_NAME = x.NAME AND o.OBJECT_TYPE = 'INDEX ' || x.KIND "
				+ "LEFT JOIN USER_TABLESPACES ts ON ts.TABLESPACE_NAME = x.TABLESPACE_NAME "
				+ "LEFT JOIN ALL_IND_STATISTICS s ON s.OWNER = x.INDEX_OWNER AND s.INDEX_NAME = x.INDEX_NAME "
				+ "AND s.OBJECT_TYPE = x.KIND AND x.NAME = CASE x.KIND WHEN 'PARTITION' THEN s.PARTITION_NAME "
				+ "ELSE s.SUBPARTITION_NAME END ORDER BY x.INDEX_OWNER, x.INDEX_NAME, x.PARENT, x.POSITION")) {
			bind(ps, only);
			if (only != null) {
				ps.setString(3, only.schemaName());
				ps.setString(4, only.tableName());
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					result.computeIfAbsent(List.of(rs.getString("INDEX_OWNER"), rs.getString("INDEX_NAME")),
							k -> new ArrayList<>())
							.add(new Object[] { rs.getString("NAME"), "SUBPARTITION".equals(rs.getString("KIND")),
									rs.getInt("OBJECT_ID"), rs.getString("STATUS"), rs.getString("COMPRESSION"),
									rs.getLong("ENTRIES"), rs.getLong("LEAF_BLOCKS"), rs.getInt("BLOCK_SIZE"),
									rs.getInt("INI_TRANS"), rs.getInt("PCT_FREE"), rs.getString("STATTYPE_LOCKED") });
				}
			}
		}
		return result;
	}

	private static String level(String kind, String parent, String filter) {
		return "SELECT p.INDEX_OWNER, p.INDEX_NAME, '" + kind + "' KIND, p." + kind + "_NAME NAME, " + parent
				+ " PARENT, p." + kind + "_POSITION POSITION, p.STATUS, p.COMPRESSION, NVL(p.NUM_ROWS, -1) ENTRIES, "
				+ "NVL(p.LEAF_BLOCKS, -1) LEAF_BLOCKS, NVL(p.INI_TRANS, 2) INI_TRANS, NVL(p.PCT_FREE, 10) PCT_FREE, "
				+ "p.TABLESPACE_NAME FROM ALL_IND_" + kind + "S p JOIN ALL_INDEXES i ON i.OWNER = p.INDEX_OWNER "
				+ "AND i.INDEX_NAME = p.INDEX_NAME JOIN ALL_USERS u ON u.USERNAME = i.TABLE_OWNER "
				+ "AND u.ORACLE_MAINTAINED = 'N' WHERE i.INDEX_TYPE <> 'LOB'" + filter;
	}

	private static void bind(PreparedStatement ps, TableIdentity only) throws SQLException {
		if (only != null) {
			ps.setString(1, only.schemaName());
			ps.setString(2, only.tableName());
		}
	}

	/** An entry has 4 bytes of overhead and a ROWID, with a length byte when it is part of the key. */
	static double entryLength(double keyLength, boolean unique, boolean globalIndex) {
		return keyLength + 4 + (globalIndex ? 10 : 6) + (unique ? 0 : 1);
	}

	static IndexKind kind(String indexType) {
		return switch (indexType) {
		case "NORMAL", "NORMAL/REV", "FUNCTION-BASED NORMAL", "FUNCTION-BASED NORMAL/REV" -> IndexKind.NONCLUSTERED;
		default -> IndexKind.OTHER;
		};
	}

	@Override
	public String readPermissionProblem(Connection connection) {
		// the ALL_ views and V$OPTION are public
		return null;
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) {
		// the server decides: the index can have another owner, and privileges can come from roles and schemas
		return null;
	}

	@Override
	public String reorganize(IndexMeasurement m) {
		Target target = target(m);
		return "ALTER INDEX " + index(m, target)
				+ (target.partition() == null ? "" : " MODIFY" + part(target)) + " COALESCE";
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		Target target = target(item.measurement());
		return "ALTER INDEX " + index(item.measurement(), target) + " REBUILD" + part(target)
				+ (item.online() ? " ONLINE" : "");
	}

	/**
	 * {@code REBUILD ONLINE} waits without limit for the transactions that are open on
	 * the table: neither {@code DDL_LOCK_TIMEOUT} nor the JDBC query timeout ends the
	 * wait. A share lock waits for the same transactions, with a limit, so it is taken
	 * and released first. A transaction that starts after it can still be waited for.
	 */
	@Override
	public void execute(Connection connection, Statement statement, IndexPlanItem item, String sql,
			Duration lockTimeout) throws SQLException {
		if (item.action() == IndexPlanItem.Action.REBUILD && item.online()) {
			try {
				statement.execute(shareLock(item.measurement(), lockTimeout));
			} catch (SQLException e) {
				throw new SQLException("The online rebuild was not started, because the table could not be locked"
						+ " within the lock timeout: " + e.getMessage(), e.getSQLState(), e.getErrorCode(), e);
			}
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
		statement.execute(sql);
	}

	static String shareLock(IndexMeasurement m, Duration lockTimeout) {
		long seconds = Math.max(1, Math.min(1_000_000, lockTimeout.plusMillis(999).toSeconds()));
		return "LOCK TABLE " + quote(m.schemaName()) + "." + quote(m.tableName()) + " IN SHARE MODE WAIT " + seconds;
	}

	/** Gathers the statistics after {@code COALESCE}; a rebuild does this itself. */
	@Override
	public String afterOperations(TableIdentity table, List<IndexPlanItem> applied) {
		StringBuilder block = new StringBuilder();
		for (IndexPlanItem item : applied) {
			if (item.action() == IndexPlanItem.Action.REORGANIZE) {
				Target target = target(item.measurement());
				block.append("DBMS_STATS.GATHER_INDEX_STATS(").append(literal(quote(target.owner()))).append(", ")
						.append(literal(quote(item.measurement().indexName())));
				if (target.partition() != null) {
					block.append(", partname => ").append(literal(quote(target.partition())))
							.append(", granularity => '").append(target.subpartition() ? "SUBPARTITION" : "PARTITION")
							.append('\'');
				}
				block.append("); ");
			}
		}
		return block.isEmpty() ? null : "BEGIN " + block + "END;";
	}

	private static String index(IndexMeasurement m, Target target) {
		return quote(target.owner()) + "." + quote(m.indexName());
	}

	private static String part(Target target) {
		return target.partition() == null ? ""
				: (target.subpartition() ? " SUBPARTITION " : " PARTITION ") + quote(target.partition());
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

	static String literal(String value) {
		return "'" + value.replace("'", "''") + "'";
	}

	/** Oracle allows no quotation mark inside a name. */
	static String quote(String name) {
		return "\"" + name + "\"";
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("Oracle has no resumable rebuild");
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("Oracle has no resumable rebuild");
	}

	@Override
	public PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}
}
