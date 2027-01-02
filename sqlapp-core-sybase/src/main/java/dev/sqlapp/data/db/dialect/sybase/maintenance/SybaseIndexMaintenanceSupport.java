/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.maintenance;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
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
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance of SAP ASE: {@code derived_stat} measures the space that the
 * entries use, and {@code REORG REBUILD} rebuilds an index while the table stays
 * available. ASE has no {@code REORG} for tables with allpages locking.
 */
public class SybaseIndexMaintenanceSupport implements IndexMaintenanceSupport {

	private static final String FROM_TABLES = " FROM sysobjects o JOIN sysusers u ON u.uid = o.uid ";

	/** User tables, without proxy tables. */
	private static final String USER_TABLES = " WHERE o.type = 'U' AND o.sysstat2 & 1024 = 0 ";

	/** {@code derived_stat} fails for a table of another owner. */
	private static final String MAY_REORGANIZE = "CASE WHEN o.uid = user_id() OR proc_role('sa_role') > 0 THEN ";

	private final Map<String, String> partitionNames = new HashMap<>();

	@Override
	public String policyProblem(IndexPolicy policy) {
		return policy.rebuild().online() == IndexPolicy.Online.OFF
				? "rebuild.online: OFF is not available on SAP ASE, whose index rebuild always runs online" : null;
	}

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		return environment(connection.getMetaData().getDatabaseMajorVersion());
	}

	static IndexEnvironment environment(int majorVersion) {
		return new IndexEnvironment("SAP ASE", majorVersion, true, true, true, false, false, false, false);
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		List<TableIdentity> tables = new ArrayList<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT o.id, u.name, o.name" + FROM_TABLES + USER_TABLES + "ORDER BY u.name, o.name")) {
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
		Map<List<Long>, Integer> partitionCounts = new HashMap<>();
		List<Row> rows = new ArrayList<>();
		// 0 is the data of the table and 255 its text and image pages
		String sql = "SELECT o.id, u.name, o.name, i.indid, i.name, lockscheme(o.id), i.status, i.status2, "
				+ "i.fill_factor, p.partitionid, p.name, data_pages(db_id(), o.id, i.indid, p.partitionid), "
				+ MAY_REORGANIZE + "derived_stat(o.id, i.indid, p.partitionid, 'space utilization') END" + FROM_TABLES
				+ "JOIN sysindexes i ON i.id = o.id JOIN syspartitions p ON p.id = i.id AND p.indid = i.indid"
				+ USER_TABLES + "AND i.indid > 0 AND i.indid < 255 " + (ids.size() == 1 ? "AND o.id = ? " : "")
				+ "ORDER BY u.name, o.name, i.indid, p.partitionid";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			if (ids.size() == 1) {
				ps.setLong(1, ids.iterator().next());
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					if (!ids.contains(rs.getLong(1))) {
						continue;
					}
					double used = rs.getDouble(13);
					Double utilization = rs.wasNull() ? null : used;
					Row row = new Row(new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)), rs.getInt(4),
							rs.getString(5), kind(rs.getString(5), rs.getString(6), rs.getInt(7), rs.getInt(8)),
							rs.getInt(9),
							rs.getInt(10), rs.getString(11), rs.getLong(12), utilization);
					rows.add(row);
					partitionCounts.merge(List.of(row.table().id(), (long) row.indexId()), 1, Integer::sum);
				}
			}
		}
		return rows.stream().map(row -> measurement(row,
				partitionCounts.get(List.of(row.table().id(), (long) row.indexId())))).toList();
	}

	/** One index partition; an index that is not partitioned has one. */
	record Row(TableIdentity table, int indexId, String name, IndexKind kind, int fillFactor, int partitionId,
			String partitionName, long pages, Double utilization) {
	}

	IndexMeasurement measurement(Row row, int partitionCount) {
		TableIdentity table = row.table();
		if (partitionCount > 1) {
			partitionNames.put(key(table.id(), row.indexId(), row.partitionId()), row.partitionName());
		}
		boolean measured = row.utilization() != null && row.utilization() >= 0;
		double density = measured ? Math.min(100, 100 * row.utilization()) : 0;
		return new IndexMeasurement(table.schemaName(), table.tableName(), table.id(), row.name(), row.indexId(),
				row.kind(), row.partitionId(), partitionCount, measured,
				measured ? fragmentation(density, row.fillFactor()) : 0, row.pages(), measured ? density : null, 1,
				false, false, true, false, false, false, null, null);
	}

	/**
	 * The unused percent of the pages, or 0 when at least half of the space that the
	 * fill factor leaves for entries is used. Above that the free space is normal
	 * for an index that grows by page splits, and a rebuild does not last.
	 */
	static double fragmentation(double density, int fillFactor) {
		double used = fillFactor > 0 ? Math.min(100, density * 100 / fillFactor) : density;
		return used < 50 ? 100 - used : 0;
	}

	/**
	 * Bit 16 of {@code status} and bit 512 of {@code status2} mark clustered indexes.
	 * {@code REORG} refuses tables with allpages locking, and does not find an index
	 * with a closing bracket in its name, however it is quoted.
	 */
	static IndexKind kind(String indexName, String lockScheme, int status, int status2) {
		if (lockScheme == null || "allpages".equals(lockScheme.trim()) || indexName.indexOf(']') >= 0) {
			return IndexKind.OTHER;
		}
		return (status & 16) != 0 || (status2 & 512) != 0 ? IndexKind.CLUSTERED : IndexKind.NONCLUSTERED;
	}

	@Override
	public String readPermissionProblem(Connection connection) {
		// the catalog is public, and tables of other owners are returned without numbers
		return null;
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) throws SQLException {
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT " + MAY_REORGANIZE + "1 ELSE 0 END FROM sysobjects o WHERE o.id = ?")) {
			ps.setLong(1, table.id());
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() && rs.getInt(1) == 0 ? "REORG needs the owner of " + table.schemaName() + "."
						+ table.tableName() + " or a login with sa_role" : null;
			}
		}
	}

	@Override
	public String reorganize(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("SAP ASE has no REORGANIZE");
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		IndexMeasurement m = item.measurement();
		String sql = "REORG REBUILD " + quote(m.schemaName()) + "." + quote(m.tableName()) + " " + quote(m.indexName());
		if (!m.partitioned()) {
			return sql;
		}
		String partition = partitionNames.get(key(m.tableId(), m.indexId(), m.partitionNumber()));
		if (partition == null) {
			throw new IllegalStateException(m.key() + " was not measured by this support");
		}
		return sql + " PARTITION " + quote(partition);
	}

	/** {@code REORG} does not find a name in double quotation marks. */
	static String quote(String name) {
		return "[" + name.replace("]", "]]") + "]";
	}

	private static String key(long tableId, int indexId, int partitionId) {
		return tableId + "." + indexId + "." + partitionId;
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("SAP ASE has no resumable rebuild");
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("SAP ASE has no resumable rebuild");
	}

	@Override
	public IndexMeasurement.PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}
}
