/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.maintenance;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.PausedRebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance on PostgreSQL 10 and later.
 * <p>
 * One statement measures every B-tree index of the tables with
 * {@code pgstatindex} of the {@code pgstattuple} extension: the fragmentation is
 * {@code leaf_fragmentation}, the page density {@code avg_leaf_density} and the
 * page count the size of the whole index. {@code pgstatindex} always reads the
 * whole index, whatever the scan mode of the policy.
 * </p>
 * <p>
 * A rebuild is {@code REINDEX INDEX CONCURRENTLY} from PostgreSQL 12 (online) or
 * {@code REINDEX INDEX}, which blocks writes. There is no {@code REORGANIZE} and
 * no resumable rebuild. A partitioned table stands for all its partitions: each
 * index of a leaf partition is measured and rebuilt under its own name, under
 * the run lock of the partitioned table. Other index methods, indexes of
 * exclusion constraints, which cannot be rebuilt concurrently, and invalid
 * indexes are listed without measurement so that their exclusion is reported.
 * </p>
 */
public class PostgresIndexMaintenanceSupport implements IndexMaintenanceSupport {

	/** The leaf tables of the requested tables, themselves when not partitioned. */
	static final String LEAVES = "WITH RECURSIVE tree(root_id, id) AS ("
			+ "SELECT c.oid, c.oid FROM pg_catalog.pg_class c WHERE c.oid = ANY (?::oid[]) "
			+ "UNION ALL SELECT tree.root_id, i.inhrelid FROM tree "
			+ "JOIN pg_catalog.pg_inherits i ON i.inhparent = tree.id "
			+ "JOIN pg_catalog.pg_class p ON p.oid = i.inhrelid AND p.relispartition), "
			+ "leaves AS (SELECT tree.root_id, c.oid AS id, c.relname, c.relowner, n.nspname FROM tree "
			+ "JOIN pg_catalog.pg_class c ON c.oid = tree.id AND c.relkind = 'r' "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace) ";

	private final String product;

	/** @param product the product name shown in plans and reasons */
	public PostgresIndexMaintenanceSupport(String product) {
		this.product = Objects.requireNonNull(product, "product");
	}

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		return environment(product, connection.getMetaData().getDatabaseMajorVersion());
	}

	/** The features of a major version. */
	static IndexEnvironment environment(String product, int majorVersion) {
		boolean concurrently = majorVersion >= 12;
		return new IndexEnvironment(product, majorVersion, concurrently, concurrently, concurrently, false, false,
				false, false);
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return userTables(connection);
	}

	/** Every user table; a partitioned table stands for its partitions. */
	static List<TableIdentity> userTables(Connection connection) throws SQLException {
		List<TableIdentity> tables = new ArrayList<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT c.oid::bigint, n.nspname, c.relname FROM pg_catalog.pg_class c "
						+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
						+ "WHERE c.relkind IN ('r', 'p') AND NOT c.relispartition AND c.relpersistence <> 't' "
						+ "AND n.nspname <> 'information_schema' AND n.nspname !~ '^pg_' "
						+ "ORDER BY n.nspname, c.relname")) {
			while (rs.next()) {
				tables.add(new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)));
			}
		}
		return tables;
	}

	@Override
	public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException {
		String schema = extensionSchema(connection);
		if (schema == null) {
			throw new SQLException(MISSING_EXTENSION);
		}
		List<IndexMeasurement> result = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(measureSql(schema))) {
			Array ids = connection.createArrayOf("bigint", tableIds.toArray());
			try {
				ps.setArray(1, ids);
				try (ResultSet rs = ps.executeQuery()) {
					while (rs.next()) {
						result.add(measurement(rs));
					}
				}
			} finally {
				ids.free();
			}
		}
		return result;
	}

	/**
	 * The measuring statement. {@code pgstatindex} is strict, so an index that is
	 * not measured passes NULL and is not read.
	 */
	static String measureSql(String extensionSchema) {
		return LEAVES + "SELECT l.nspname, l.relname, l.root_id::bigint, ic.relname, x.indexrelid::bigint, am.amname, "
				+ "x.indisvalid, x.indisexclusion, s.leaf_fragmentation, s.avg_leaf_density, "
				+ "s.index_size / pg_catalog.current_setting('block_size')::bigint AS pages, s.index_size IS NOT NULL "
				+ "FROM leaves l JOIN pg_catalog.pg_index x ON x.indrelid = l.id "
				+ "JOIN pg_catalog.pg_class ic ON ic.oid = x.indexrelid JOIN pg_catalog.pg_am am ON am.oid = ic.relam "
				+ "LEFT JOIN LATERAL " + quote(extensionSchema) + ".pgstatindex(CASE WHEN am.amname = 'btree' "
				+ "AND x.indisvalid AND NOT x.indisexclusion THEN x.indexrelid::regclass END) s ON true "
				+ "ORDER BY l.nspname, l.relname, ic.relname";
	}

	private static IndexMeasurement measurement(ResultSet rs) throws SQLException {
		boolean exclusion = rs.getBoolean(8);
		boolean measured = rs.getBoolean(12);
		double fragmentation = number(rs.getDouble(9));
		double density = rs.getDouble(10);
		return new IndexMeasurement(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4),
				(int) rs.getLong(5), kind(rs.getString(6), exclusion), 1, 1, measured, fragmentation, rs.getLong(11),
				measured && !Double.isNaN(density) ? density : null, 1, !rs.getBoolean(7), false, true, false, false,
				false, null, null);
	}

	/** An index without leaf pages has the fragmentation NaN. */
	private static double number(double value) {
		return Double.isNaN(value) ? 0 : value;
	}

	static IndexKind kind(String method, boolean exclusion) {
		if (exclusion) {
			return IndexKind.OTHER;
		}
		return switch (method) {
		case "btree" -> IndexKind.NONCLUSTERED;
		case "hash" -> IndexKind.HASH;
		default -> IndexKind.OTHER;
		};
	}

	private static final String MISSING_EXTENSION = "Index maintenance on PostgreSQL measures with the pgstattuple"
			+ " extension, which is not installed in this database: run CREATE EXTENSION pgstattuple";

	private static final String FUNCTION = "FROM pg_catalog.pg_extension e "
			+ "JOIN pg_catalog.pg_depend d ON d.refclassid = 'pg_catalog.pg_extension'::regclass "
			+ "AND d.refobjid = e.oid AND d.classid = 'pg_catalog.pg_proc'::regclass AND d.deptype = 'e' "
			+ "JOIN pg_catalog.pg_proc p ON p.oid = d.objid AND p.proname = 'pgstatindex' "
			+ "AND p.proargtypes[0] = 'pg_catalog.regclass'::regtype "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace WHERE e.extname = 'pgstattuple'";

	private static String extensionSchema(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT n.nspname " + FUNCTION)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	@Override
	public String readPermissionProblem(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT pg_catalog.has_schema_privilege(n.oid, 'USAGE') "
						+ "AND pg_catalog.has_function_privilege(p.oid, 'EXECUTE') " + FUNCTION)) {
			if (!rs.next()) {
				return MISSING_EXTENSION;
			}
			return rs.getBoolean(1) ? null
					: "The user needs EXECUTE on pgstatindex(regclass) and USAGE on its schema to measure indexes,"
							+ " for example through the role pg_stat_scan_tables";
		}
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) throws SQLException {
		boolean maintain = connection.getMetaData().getDatabaseMajorVersion() >= 17;
		String sql = LEAVES + "SELECT l.nspname, l.relname FROM leaves l "
				+ "WHERE NOT pg_catalog.pg_has_role(l.relowner, 'USAGE')"
				+ (maintain ? " AND NOT pg_catalog.has_table_privilege(l.id, 'MAINTAIN')" : "")
				+ " ORDER BY 1, 2 LIMIT 1";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			Array ids = connection.createArrayOf("bigint", new Object[] { table.id() });
			try {
				ps.setArray(1, ids);
				try (ResultSet rs = ps.executeQuery()) {
					return rs.next() ? "The user must own " + rs.getString(1) + "." + rs.getString(2)
							+ (maintain ? " or have MAINTAIN on it" : "") + " to rebuild its indexes" : null;
				}
			} finally {
				ids.free();
			}
		}
	}

	static String quote(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	@Override
	public String reorganize(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("PostgreSQL has no REORGANIZE");
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		IndexMeasurement m = item.measurement();
		return "REINDEX INDEX " + (item.online() ? "CONCURRENTLY " : "") + quote(m.schemaName()) + "."
				+ quote(m.indexName());
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("PostgreSQL has no resumable rebuild");
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("PostgreSQL has no resumable rebuild");
	}

	@Override
	public PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}
}
