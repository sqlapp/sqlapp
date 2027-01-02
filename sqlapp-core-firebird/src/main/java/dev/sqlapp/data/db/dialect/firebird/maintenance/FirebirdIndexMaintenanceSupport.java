/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.maintenance;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.firebirdsql.gds.ISCConstants;
import org.firebirdsql.gds.ServiceRequestBuffer;
import org.firebirdsql.gds.TransactionParameterBuffer;
import org.firebirdsql.gds.impl.DbAttachInfo;
import org.firebirdsql.gds.ng.FbService;
import org.firebirdsql.gds.ng.IConnectionProperties;
import org.firebirdsql.jaybird.fb.constants.SpbItems;
import org.firebirdsql.jaybird.fb.constants.TpbItems;
import org.firebirdsql.jdbc.FirebirdConnection;
import org.firebirdsql.management.FBServiceManager;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance of Firebird 4.0 and later. The numbers are those of
 * {@code gstat -i}, read through the service manager with the login of the
 * connection. {@code ALTER INDEX ... ACTIVE} rebuilds an active index.
 * <p>
 * A rebuild that fails, such as with a lock timeout, leaves the index unused until
 * the next rebuild, although the catalog shows it as active (seen on 4.0.2 and
 * 5.0.0). The table is therefore reserved first, so that a lock timeout comes
 * before the rebuild. Unique indexes and those of foreign keys are left out: for
 * them, such a failure let duplicate keys in, and changes of the tables of a
 * foreign key ended with an internal consistency check.
 * </p>
 */
public class FirebirdIndexMaintenanceSupport implements IndexMaintenanceSupport {

	/** With more tables, one pass over the whole database is used. */
	private static final int MAX_TABLES = 100;
	/** gstat takes a list that is separated by spaces. */
	private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z0-9_$]+");

	private static final Pattern TABLE = Pattern.compile("\\S.* \\((\\d+)\\)");
	private static final Pattern INDEX = Pattern.compile("    Index .* \\((\\d+)\\)");
	private static final Pattern LEAVES = Pattern.compile("\\s.*leaf buckets: (\\d+), nodes: \\d+");
	private static final Pattern FILL = Pattern.compile("\\s+(\\d+) - +(\\d+)% = (\\d+)");

	private static final String USER_TABLES = "COALESCE(r.RDB$RELATION_TYPE, 0) = 0 AND r.RDB$VIEW_BLR IS NULL "
			+ "AND r.RDB$EXTERNAL_FILE IS NULL AND COALESCE(r.RDB$SYSTEM_FLAG, 0) = 0";

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		return environment(connection.getMetaData().getDatabaseMajorVersion());
	}

	static IndexEnvironment environment(int majorVersion) {
		return new IndexEnvironment("Firebird", majorVersion, false, false, false, false, false, false, false);
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		List<TableIdentity> tables = new ArrayList<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT r.RDB$RELATION_ID, TRIM(TRAILING FROM r.RDB$RELATION_NAME) "
						+ "FROM RDB$RELATIONS r WHERE " + USER_TABLES + " ORDER BY 2")) {
			while (rs.next()) {
				tables.add(new TableIdentity(rs.getLong(1), "", rs.getString(2)));
			}
		}
		return tables;
	}

	/** The leaf pages of an index and the percent of them that is used. */
	record Leaves(long pages, double density) {
	}

	@Override
	public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException {
		Set<Long> ids = new HashSet<>(tableIds);
		if (ids.isEmpty()) {
			return List.of();
		}
		String filter = ids.size() > MAX_TABLES ? ""
				: " AND r.RDB$RELATION_ID IN (" + String.join(", ", ids.stream().map(String::valueOf).toList()) + ")";
		Map<String, Leaves> leaves = null;
		List<IndexMeasurement> result = new ArrayList<>();
		record Index(TableIdentity table, String name, Integer number, boolean inactive, boolean guarded) {
		}
		List<Index> indexes = new ArrayList<>();
		Set<String> tables = new HashSet<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT r.RDB$RELATION_ID, TRIM(TRAILING FROM r.RDB$RELATION_NAME), "
						+ "TRIM(TRAILING FROM i.RDB$INDEX_NAME), i.RDB$INDEX_ID, COALESCE(i.RDB$INDEX_INACTIVE, 0), "
						+ "CASE WHEN i.RDB$UNIQUE_FLAG = 1 OR i.RDB$FOREIGN_KEY IS NOT NULL THEN 1 ELSE 0 END "
						+ "FROM RDB$INDICES i JOIN RDB$RELATIONS r ON r.RDB$RELATION_NAME = i.RDB$RELATION_NAME WHERE "
						+ USER_TABLES + filter + " ORDER BY 2, 3")) {
			while (rs.next()) {
				if (ids.contains(rs.getLong(1))) {
					int number = rs.getInt(4);
					indexes.add(new Index(new TableIdentity(rs.getLong(1), "", rs.getString(2)), rs.getString(3),
							rs.wasNull() ? null : number, rs.getInt(5) != 0, rs.getInt(6) != 0));
					tables.add(rs.getString(2));
				}
			}
		}
		int id = 0;
		for (Index index : indexes) {
			if (leaves == null) {
				leaves = leaves(statistics(connection, tables).lines().toList());
			}
			Leaves found = index.number() == null || index.inactive() ? null
					: leaves.get(key(index.table().id(), index.number() - 1));
			result.add(measurement(index.table(), index.name(), ++id, index.inactive(), index.guarded(), found));
		}
		return result;
	}

	/**
	 * Pages that are half full are normal after splits, so that only a density below
	 * 50 percent counts as fragmentation.
	 */
	static IndexMeasurement measurement(TableIdentity table, String name, int id, boolean inactive, boolean guarded,
			Leaves leaves) {
		Double density = leaves == null ? null : leaves.density();
		return new IndexMeasurement(table.schemaName(), table.tableName(), table.id(), name, id,
				guarded ? IndexKind.OTHER : IndexKind.NONCLUSTERED, 1, 1, leaves != null, density != null && density < 50 ? 100 - density : 0,
				leaves == null ? 0 : leaves.pages(), density, 1, inactive, false, true, false, false, false, null, null);
	}

	private static String key(long tableId, long index) {
		return tableId + "/" + index;
	}

	/** Reads the output of gstat by the IDs, because the encoding of the names is not known. */
	static Map<String, Leaves> leaves(List<String> lines) {
		Map<String, Leaves> result = new HashMap<>();
		String table = null;
		String index = null;
		long pages = 0;
		long counted = 0;
		double sum = 0;
		for (String line : lines) {
			Matcher matcher;
			if ((matcher = TABLE.matcher(line)).matches()) {
				table = matcher.group(1);
				index = null;
			} else if (table != null && (matcher = INDEX.matcher(line)).matches()) {
				index = key(Long.parseLong(table), Long.parseLong(matcher.group(1)));
				pages = 0;
				counted = 0;
				sum = 0;
			} else if (index != null && (matcher = LEAVES.matcher(line)).matches()) {
				pages = Long.parseLong(matcher.group(1));
			} else if (index != null && (matcher = FILL.matcher(line)).matches()) {
				long count = Long.parseLong(matcher.group(3));
				counted += count;
				// the middle of the range
				sum += count * (Integer.parseInt(matcher.group(1)) + Integer.parseInt(matcher.group(2)) + 1) / 2.0;
				if (counted > 0) {
					result.put(index, new Leaves(pages, sum / counted));
				}
			}
		}
		return result;
	}

	private static String statistics(Connection connection, Set<String> tables) throws SQLException {
		IConnectionProperties login = connection.unwrap(FirebirdConnection.class).getFbDatabase()
				.getConnectionProperties();
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		StatisticsService service = new StatisticsService(login, databaseFile(connection));
		service.setLogger(output);
		service.run(tables);
		return output.toString(StandardCharsets.UTF_8);
	}

	private static String databaseFile(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT MON$DATABASE_NAME FROM MON$DATABASE")) {
			rs.next();
			return rs.getString(1);
		}
	}

	/** The index pages of some tables; the StatisticsManager of Jaybird also reads their data pages. */
	private static final class StatisticsService extends FBServiceManager {
		StatisticsService(IConnectionProperties login, String databaseFile) throws SQLException {
			super(login.getType() == null ? "PURE_JAVA" : login.getType());
			DbAttachInfo server = server(login);
			setServerName(server.serverName());
			setPortNumber(server.portNumber());
			setDatabase(databaseFile);
			setUser(login.getUser());
			setPassword(login.getPassword());
			if (login.getRoleName() != null) {
				setRoleName(login.getRoleName());
			}
			setAuthPlugins(login.getAuthPlugins());
			setWireCrypt(login.getWireCrypt());
			setEnableProtocol(login.getEnableProtocol());
			setDbCryptConfig(login.getDbCryptConfig());
		}

		void run(Set<String> tables) throws SQLException {
			boolean listed = tables.size() <= MAX_TABLES
					&& tables.stream().allMatch(name -> PLAIN_NAME.matcher(name).matches());
			try (FbService service = attachServiceManager()) {
				ServiceRequestBuffer request = createRequestBuffer(service, ISCConstants.isc_action_svc_db_stats,
						ISCConstants.isc_spb_sts_idx_pages | (listed ? ISCConstants.isc_spb_sts_table : 0));
				if (listed) {
					request.addArgument(SpbItems.isc_spb_command_line, String.join(" ", tables));
				}
				executeServicesOperation(service, request);
			}
		}
	}

	/** The server of a connection, whose URL can be in the property of the database name. */
	static DbAttachInfo server(IConnectionProperties login) throws SQLException {
		return login.getServerName() != null || login.getDatabaseName() == null ? DbAttachInfo.of(login)
				: DbAttachInfo.parseConnectString(login.getDatabaseName());
	}

	@Override
	public String readPermissionProblem(Connection connection) throws SQLException {
		if (!connection.isWrapperFor(FirebirdConnection.class)) {
			return "The index statistics of Firebird need a connection of the Jaybird driver";
		}
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT RDB$SYSTEM_PRIVILEGE(USE_GSTAT_UTILITY) "
						+ "AND RDB$SYSTEM_PRIVILEGE(IGNORE_DB_TRIGGERS) FROM RDB$DATABASE")) {
			rs.next();
			return rs.getBoolean(1) ? null
					: "The index statistics need the system privileges USE_GSTAT_UTILITY and IGNORE_DB_TRIGGERS";
		}
	}

	/** The server names the missing privilege in its error, and the index is unchanged. */
	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) {
		return null;
	}

	@Override
	public String reorganize(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("Firebird has no REORGANIZE");
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		return "ALTER INDEX \"" + item.measurement().indexName().replace("\"", "\"\"") + "\" ACTIVE";
	}

	/** Runs the rebuild in a transaction that reserves the table. */
	@Override
	public void execute(Connection connection, Statement statement, IndexPlanItem item, String sql,
			Duration lockTimeout) throws SQLException {
		if (!connection.getAutoCommit()) {
			throw new SQLException("An index of Firebird is rebuilt in a transaction of its own; use auto-commit");
		}
		FirebirdConnection firebird = connection.unwrap(FirebirdConnection.class);
		int isolation = connection.getTransactionIsolation();
		TransactionParameterBuffer saved = firebird.getTransactionParameters(isolation);
		TransactionParameterBuffer reserving = saved.deepCopy();
		reserving.addArgument(TpbItems.isc_tpb_lock_write, item.measurement().tableName());
		reserving.addArgument(TpbItems.isc_tpb_protected);
		firebird.setTransactionParameters(isolation, reserving);
		try {
			statement.execute(sql);
		} finally {
			firebird.setTransactionParameters(isolation, saved);
		}
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("Firebird has no resumable rebuild");
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("Firebird has no resumable rebuild");
	}

	@Override
	public IndexMeasurement.PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}
}
