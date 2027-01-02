/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.maintenance;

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
import java.util.regex.Pattern;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance of Informix: compares the pages of an index with the space
 * that its entries need at most, and runs {@code index repack shrink} of the SQL
 * administration API, which keeps the table available.
 */
public class InformixIndexMaintenanceSupport implements IndexMaintenanceSupport {

	/** Row identifier, delete flag and slot of an entry. */
	private static final int ENTRY_OVERHEAD = 9;
	/** The same for a partition of Informix 15 with long row identifiers; measured on 15.0.1.0.3. */
	private static final int LONG_ENTRY_OVERHEAD = 13;
	/** The bit of {@code sysptnhdr.flags} that such partitions have. */
	private static final long LONG_ROW_IDENTIFIERS = 0x400000000L;
	/** Header and trailer of a page. */
	private static final int PAGE_OVERHEAD = 28;
	private static final int BTREE = 1;
	private static final int NO_CONNECT_PERMISSION = -387;

	private static final Pattern PLAIN_KEYS = Pattern.compile("-?\\d+ \\[1\\](, -?\\d+ \\[1\\])*");

	private static final String USER_TABLES = "t.tabtype = 'T' AND t.tabid > 99";

	private final Map<String, String> indexOwners = new HashMap<>();

	@Override
	public String policyProblem(IndexPolicy policy) {
		return policy.rebuild().online() == IndexPolicy.Online.OFF
				? "rebuild.online: OFF is not available on Informix, whose index repack always runs online" : null;
	}

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		return environment(connection.getMetaData().getDatabaseMajorVersion());
	}

	static IndexEnvironment environment(int majorVersion) {
		return new IndexEnvironment("Informix", majorVersion, true, true, true, false, false, false, false);
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		List<TableIdentity> tables = new ArrayList<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT t.tabid, TRIM(t.owner), t.tabname FROM \"informix\".systables t WHERE "
						+ USER_TABLES + " ORDER BY 2, 3")) {
			while (rs.next()) {
				tables.add(new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)));
			}
		}
		return tables;
	}

	@Override
	public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException {
		Set<Long> ids = new HashSet<>(tableIds);
		if (ids.isEmpty()) {
			return List.of();
		}
		String filter = USER_TABLES + (ids.size() == 1 ? " AND t.tabid = " + ids.iterator().next() : "");
		Map<Long, Long> rows = new HashMap<>();
		// a table that is not fragmented has its partition in systables
		query(connection, "SELECT t.tabid, h.nrows FROM \"informix\".systables t, sysmaster:sysptnhdr h "
				+ "WHERE h.partnum = t.partnum AND t.partnum > 0 AND " + filter + " UNION ALL "
				+ "SELECT t.tabid, h.nrows FROM \"informix\".systables t, \"informix\".sysfragments f, sysmaster:sysptnhdr h "
				+ "WHERE f.tabid = t.tabid AND f.fragtype = 'T' AND h.partnum = f.partn AND " + filter,
				rs -> rows.merge(rs.getLong(1), rs.getLong(2), Long::sum));
		Map<List<Long>, Integer> lengths = new HashMap<>();
		query(connection, "SELECT t.tabid, c.colno, c.coltype, c.collength, c.extended_id FROM \"informix\".systables t, "
				+ "\"informix\".syscolumns c WHERE c.tabid = t.tabid AND " + filter,
				rs -> lengths.put(List.of(rs.getLong(1), rs.getLong(2)),
						keyLength(rs.getInt(3), rs.getInt(4), rs.getInt(5))));
		Map<List<Object>, Space> spaces = new HashMap<>();
		query(connection, "SELECT t.tabid, f.indexname, h.npused, h.pagesize, h.flags FROM \"informix\".systables t, "
				+ "\"informix\".sysfragments f, sysmaster:sysptnhdr h WHERE f.tabid = t.tabid AND f.fragtype = 'I' "
				+ "AND h.partnum = f.partn AND " + filter,
				rs -> spaces.merge(List.of(rs.getLong(1), rs.getString(2)), space(rs.getLong(3), rs.getInt(4), rs.getLong(5)),
						Space::plus));
		List<IndexMeasurement> result = new ArrayList<>();
		int[] number = { 0 };
		query(connection, "SELECT t.tabid, TRIM(t.owner), t.tabname, i.idxname, TRIM(i.owner), i.amid, i.clustered, "
				+ "i.indexkeys::lvarchar, o.state FROM \"informix\".systables t, \"informix\".sysindices i, "
				+ "OUTER \"informix\".sysobjstate o WHERE i.tabid = t.tabid AND o.tabid = i.tabid AND o.name = i.idxname "
				+ "AND o.objtype = 'I' AND " + filter + " ORDER BY 2, 3, 4", rs -> {
					long id = rs.getLong(1);
					if (ids.contains(id)) {
						TableIdentity table = new TableIdentity(id, rs.getString(2), rs.getString(3));
						String name = rs.getString(4);
						result.add(measurement(table, name, rs.getString(5), ++number[0],
								kind(rs.getInt(6), rs.getString(7), rs.getString(8)), !"E".equals(trim(rs.getString(9))),
								keyLength(id, rs.getString(8), lengths), rows.get(id), spaces.get(List.of(id, name))));
					}
				});
		return result;
	}

	/** The used pages of the partitions of an index. */
	record Space(long pages, int pageSize, int entryOverhead) {
		Space plus(Space other) {
			return new Space(pages + other.pages, Math.max(pageSize, other.pageSize),
					Math.max(entryOverhead, other.entryOverhead));
		}
	}

	static Space space(long pages, int pageSize, long flags) {
		return new Space(pages, pageSize,
				(flags & LONG_ROW_IDENTIFIERS) != 0 ? LONG_ENTRY_OVERHEAD : ENTRY_OVERHEAD);
	}

	IndexMeasurement measurement(TableIdentity table, String name, String owner, int id, IndexKind kind,
			boolean disabled, int keyLength, Long rows, Space space) {
		indexOwners.put(key(table.id(), name), owner);
		boolean measured = keyLength > 0 && rows != null && space != null;
		double density = measured ? density(rows, keyLength, space) : 0;
		return new IndexMeasurement(table.schemaName(), table.tableName(), table.id(), name, id, kind, 1, 1, measured,
				measured && density < 50 ? 100 - density : 0, space == null ? 0 : space.pages(),
				measured ? density : null, 1, disabled, false, true, false, false, false, null, null);
	}

	/**
	 * The percent of the pages that the entries need at most: every entry is
	 * counted with the longest key. Shorter keys and repeated keys need less, so an
	 * index can have more free space than this shows, but not less.
	 */
	static double density(long rows, int keyLength, Space space) {
		if (space.pages() == 0) {
			return 100;
		}
		double needed = (double) rows * (keyLength + space.entryOverhead()) / (space.pageSize() - PAGE_OVERHEAD);
		return Math.min(100, 100 * needed / space.pages());
	}

	private static boolean plain(String indexKeys) {
		return indexKeys != null && PLAIN_KEYS.matcher(indexKeys.trim()).matches();
	}

	/** The longest key of an index, or 0 when it is not known, such as for a functional index. */
	static int keyLength(long tableId, String indexKeys, Map<List<Long>, Integer> lengths) {
		if (!plain(indexKeys)) {
			return 0;
		}
		int length = 0;
		for (String key : indexKeys.trim().split(", ")) {
			long column = Math.abs(Long.parseLong(key.substring(0, key.indexOf(' '))));
			int columnLength = lengths.getOrDefault(List.of(tableId, column), 0);
			if (columnLength <= 0) {
				return 0;
			}
			length += columnLength;
		}
		return length;
	}

	/** The most bytes of a column in a key, from {@code syscolumns}, or 0 when it is not known. */
	static int keyLength(int columnType, int columnLength, int extendedId) {
		return switch (columnType & 0xFF) {
		// the low byte is the maximum size, the high byte the reserved space
		case 13, 16 -> (columnLength & 0xFF) + 1;
		// the high byte is the number of digits, two in each byte
		case 5, 8, 10, 14 -> (columnLength >> 8 & 0xFF) / 2 + 2;
		// LVARCHAR is the only known type of variable length
		case 40 -> extendedId == 1 ? columnLength + 3 : 0;
		case 0, 1, 2, 3, 4, 6, 7, 15, 17, 18, 52, 53 -> columnLength;
		default -> 0;
		};
	}

	/** Informix 14.10 refuses to repack a functional index. */
	static IndexKind kind(int accessMethod, String clustered, String indexKeys) {
		if (accessMethod != BTREE || !plain(indexKeys)) {
			return IndexKind.OTHER;
		}
		return "C".equals(trim(clustered)) ? IndexKind.CLUSTERED : IndexKind.NONCLUSTERED;
	}

	private static String trim(String value) {
		return value == null ? null : value.trim();
	}

	@FunctionalInterface
	private interface RowHandler {
		void accept(ResultSet rs) throws SQLException;
	}

	private static void query(Connection connection, String sql, RowHandler handler) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
			while (rs.next()) {
				handler.accept(rs);
			}
		}
	}

	@Override
	public String readPermissionProblem(Connection connection) {
		// the catalog and sysmaster are public
		return null;
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT FIRST 1 tabid FROM sysadmin:systables")) {
			return null;
		} catch (SQLException e) {
			if (e.getErrorCode() == NO_CONNECT_PERMISSION) {
				return "The SQL administration API needs a user of the DBSA group, or a user with the connect privilege"
						+ " on the database sysadmin and a privilege granted with sysadmin:task('grant admin', ...)";
			}
			throw e;
		}
	}

	@Override
	public String reorganize(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("Informix has no REORGANIZE");
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		IndexMeasurement m = item.measurement();
		String owner = indexOwners.get(key(m.tableId(), m.indexName()));
		if (owner == null) {
			throw new IllegalStateException(m.key() + " was not measured by this support");
		}
		return "EXECUTE FUNCTION sysadmin:task('index repack shrink', " + literal(m.indexName())
				+ ", DBINFO('dbname'), " + literal(owner) + ")";
	}

	/**
	 * The repack waits for the transactions that are open on the table, and neither
	 * the lock mode nor the JDBC query timeout ends the wait. A share lock waits for
	 * the same transactions up to the lock timeout of the session, so it is taken
	 * and released first. The API returns a failure as text.
	 */
	@Override
	public void execute(Connection connection, Statement statement, IndexPlanItem item, String sql,
			Duration lockTimeout) throws SQLException {
		shareLock(connection, statement, item.measurement());
		try (ResultSet rs = statement.executeQuery(sql)) {
			String message = rs.next() ? trim(rs.getString(1)) : null;
			if (message == null || !message.startsWith("Succeeded")) {
				throw new SQLException("The index was not repacked: " + message);
			}
		}
	}

	private static void shareLock(Connection connection, Statement statement, IndexMeasurement m) throws SQLException {
		boolean autoCommit = connection.getAutoCommit();
		if (autoCommit) {
			connection.setAutoCommit(false);
		}
		try {
			statement.execute("LOCK TABLE " + quote(m.schemaName()) + "." + quote(m.tableName()) + " IN SHARE MODE");
			connection.commit();
		} catch (SQLException e) {
			connection.rollback();
			throw new SQLException("The repack was not started, because the table could not be locked within the lock"
					+ " timeout: " + e.getMessage(), e.getSQLState(), e.getErrorCode(), e);
		} finally {
			if (autoCommit) {
				connection.setAutoCommit(true);
			}
		}
	}

	private static String quote(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	private static String key(long tableId, String indexName) {
		return tableId + "." + indexName;
	}

	private static String literal(String value) {
		return "'" + value.replace("'", "''") + "'";
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("Informix has no resumable rebuild");
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("Informix has no resumable rebuild");
	}

	@Override
	public IndexMeasurement.PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}
}
