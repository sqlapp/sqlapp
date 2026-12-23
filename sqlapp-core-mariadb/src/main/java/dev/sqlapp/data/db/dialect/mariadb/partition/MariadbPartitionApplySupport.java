/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.partition;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionApplySupport;
import dev.sqlapp.data.db.partition.DatabaseIdentity;
import dev.sqlapp.data.db.partition.ParentTableIdentity;
import dev.sqlapp.data.db.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;

/**
 * Database operations of partition maintenance on MariaDB 10.5 and later.
 * <ul>
 * <li>Timeouts: {@code lock_wait_timeout} in whole seconds and
 * {@code max_statement_time} in fractional seconds (unlike MySQL's
 * {@code max_execution_time}).</li>
 * <li>Identity: Galera cluster UUID ({@code wsrep_cluster_state_uuid}) when in
 * a primary Galera cluster, otherwise
 * {@code mariadb-server:<hostname>:<port>:<server_id>}.</li>
 * <li>InnoDB table IDs: read from {@code information_schema.INNODB_SYS_TABLES}
 * (matching both {@code #P#} and {@code #p#} partition suffixes).</li>
 * <li>View dependency checks: read from {@code information_schema.VIEWS}
 * (MariaDB does not have {@code VIEW_TABLE_USAGE}).</li>
 * <li>Detach: on MariaDB 10.7+ ({@code nativeConvert = true}), executes the
 * single atomic {@code ALTER TABLE ... CONVERT PARTITION ... TO TABLE}
 * statement; on MariaDB 10.5/10.6 ({@code nativeConvert = false}), executes the
 * 6-step exchange + drop workflow with recovery.</li>
 * </ul>
 * See {@code docs/development/partition-mariadb.md}.
 */
public class MariadbPartitionApplySupport extends MySqlPartitionApplySupport {

	/** {@code ER_STATEMENT_TIMEOUT}: {@code max_statement_time} exceeded. */
	public static final int ER_STATEMENT_TIMEOUT = 1969;

	private static final String ZERO_UUID = "00000000-0000-0000-0000-000000000000";

	private final boolean nativeConvert;

	public MariadbPartitionApplySupport(boolean nativeConvert) {
		this.nativeConvert = nativeConvert;
	}

	@Override
	protected String productLabel() {
		return "MariaDB";
	}

	@Override
	protected String statementTimeoutVariable() {
		return "max_statement_time";
	}

	/**
	 * MariaDB {@code max_statement_time} is in seconds (floating-point).
	 */
	@Override
	protected String formatStatementTimeout(Duration statementTimeout) {
		long millis = Math.max(1L, statementTimeout.toMillis());
		return BigDecimal.valueOf(millis, 3).toPlainString();
	}

	@Override
	protected boolean isValidSettingValue(String value) {
		return value != null && value.matches("[0-9]+(\\.[0-9]+)?");
	}

	@Override
	protected boolean settingValuesEqual(String expected, String actual) {
		if (expected.equals(actual)) {
			return true;
		}
		if (isValidSettingValue(expected) && isValidSettingValue(actual)) {
			return new BigDecimal(expected).compareTo(new BigDecimal(actual)) == 0;
		}
		return false;
	}

	@Override
	protected String innodbTablesTable() {
		return "information_schema.INNODB_SYS_TABLES";
	}

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try {
			String galeraUuid = galeraClusterUuid(connection);
			if (galeraUuid != null) {
				return new DatabaseIdentity("mariadb-galera:" + galeraUuid, galeraUuid, "mariadb");
			}
			try (Statement statement = connection.createStatement();
					ResultSet rs = statement.executeQuery("SELECT @@hostname, @@port, @@server_id")) {
				if (!rs.next()) {
					return DatabaseIdentity.UNKNOWN;
				}
				String hostname = rs.getString(1);
				String port = rs.getString(2);
				String serverId = rs.getString(3);
				if (hostname == null || port == null || serverId == null) {
					return DatabaseIdentity.UNKNOWN;
				}
				return new DatabaseIdentity("mariadb-server:" + hostname + ":" + port + ":" + serverId, serverId,
						"mariadb");
			}
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	private static String galeraClusterUuid(Connection connection) {
		try {
			String wsrepOn = queryString(connection, "SELECT @@wsrep_on");
			if (wsrepOn == null || (!"1".equals(wsrepOn.trim()) && !"ON".equalsIgnoreCase(wsrepOn.trim()))) {
				return null;
			}
			String status = showGlobalStatus(connection, "wsrep_cluster_status");
			if (!"Primary".equalsIgnoreCase(status)) {
				return null;
			}
			String uuid = showGlobalStatus(connection, "wsrep_cluster_state_uuid");
			if (uuid == null || uuid.isEmpty() || ZERO_UUID.equals(uuid)) {
				return null;
			}
			return uuid;
		} catch (SQLException e) {
			return null;
		}
	}

	private static String showGlobalStatus(Connection connection, String variable) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SHOW GLOBAL STATUS LIKE ?")) {
			statement.setString(1, variable);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? rs.getString(2) : null;
			}
		}
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		int minor = connection.getMetaData().getDatabaseMinorVersion();
		if (major < 10 || (major == 10 && minor < 5)) {
			return "Partition maintenance needs MariaDB 10.5 or later: "
					+ connection.getMetaData().getDatabaseProductVersion();
		}
		return null;
	}

	/**
	 * MariaDB 10.7+ {@code CONVERT PARTITION ... TO TABLE} requires {@code PROCESS}
	 * (for {@code INNODB_SYS_TABLES}), {@code ALTER} and {@code DROP} on the table,
	 * and {@code CREATE} and {@code INSERT} on its database. MariaDB 10.5/10.6
	 * additionally requires {@code SELECT} on the table and {@code LOCK TABLES} on
	 * its database for the exchange workflow.
	 */
	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, ParentTableIdentity parent,
			String partitionSchemaName) throws SQLException {
		if (!nativeConvert) {
			return super.checkDetachPermissions(connection, parent, partitionSchemaName);
		}
		if (partitionSchemaName != null && !partitionSchemaName.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"A MariaDB partition is in the database of its table, not in " + partitionSchemaName);
		}
		if (!isPlain(parent.schemaName()) || !isPlain(parent.tableName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED, plainNamesMessage());
		}
		List<String> missing = new ArrayList<>();
		if (!hasGlobalPrivilege(connection, "PROCESS")) {
			missing.add("PROCESS");
		}
		for (String privilege : List.of("ALTER", "DROP")) {
			if (!hasPrivilege(connection, parent.schemaName(), parent.tableName(), privilege)) {
				missing.add(privilege);
			}
		}
		for (String privilege : List.of("CREATE", "INSERT")) {
			if (!hasSchemaPrivilege(connection, parent.schemaName(), privilege)) {
				missing.add(privilege + " on the database");
			}
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"Detaching from " + parent.schemaName() + "." + parent.tableName()
								+ " needs privileges that are not granted directly to the user: " + missing
								+ " (privileges through roles are not seen)");
	}

	@Override
	public PartitionState partitionState(Connection connection, ParentTableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		if (!nativeConvert) {
			return super.partitionState(connection, parent, schemaName, tableName);
		}
		if (schemaName == null || !schemaName.equals(parent.schemaName())) {
			return PartitionState.missing();
		}
		requirePlain(parent.schemaName(), parent.tableName(), tableName);
		boolean partition = partitionExists(connection, parent, tableName);
		if (partition) {
			Long partitionId = innodbId(connection, partitionKey(parent, tableName), false);
			return new PartitionState(partitionId, PartitionState.Kind.ATTACHED);
		}
		Boolean partitioned = tablePartitioned(connection, schemaName, tableName);
		if (partitioned != null) {
			Long tableId = innodbId(connection, innodbName(schemaName) + "/" + innodbName(tableName), partitioned);
			return new PartitionState(tableId,
					partitioned ? PartitionState.Kind.NOT_ORDINARY : PartitionState.Kind.DETACHED);
		}
		return PartitionState.missing();
	}

	@Override
	public List<String> pendingDetaches(Connection connection, ParentTableIdentity parent) throws SQLException {
		return nativeConvert ? List.of() : super.pendingDetaches(connection, parent);
	}

	@Override
	public void executeDetach(Connection connection, ParentTableIdentity parent, PlannedPartition detach,
			List<String> executed) throws SQLException {
		if (!nativeConvert) {
			super.executeDetach(connection, parent, detach, executed);
			return;
		}
		List<SqlOperation> sql = detach.sql();
		if (sql.size() != 1) {
			throw new SQLException("A MariaDB 10.7+ CONVERT PARTITION detach has 1 statement, not " + sql.size(),
					"HY000");
		}
		requirePlain(parent.schemaName(), parent.tableName(), detach.name());
		int timeout = detachTimeoutSeconds(connection);
		if (!requireNoNullKeyRows(connection, parent, detach.name())) {
			run(connection, sql.get(0), timeout, executed);
			return;
		}
		// the lowest partition was read: read it again with writes kept out, as the
		// detach by EXCHANGE PARTITION does, and convert it under the same lock
		String lock = "LOCK TABLES " + quoted(parent.schemaName()) + "." + quoted(parent.tableName()) + " WRITE";
		run(connection, new SqlOperation(lock, SqlType.LOCK), timeout, executed);
		try {
			requireNoNullKeyRows(connection, parent, detach.name());
			run(connection, sql.get(0), timeout, executed);
		} finally {
			run(connection, new SqlOperation("UNLOCK TABLES", SqlType.LOCK), timeout, executed);
		}
	}

	private static String quoted(String identifier) {
		return "`" + identifier.replace("`", "``") + "`";
	}

	/**
	 * MariaDB {@code INNODB_SYS_TABLES} stores partition names with {@code #P#} (or
	 * {@code #p#}), so partition lookups match case-insensitively on {@code NAME}.
	 */
	@Override
	protected Long innodbId(Connection connection, String name, boolean partitioned) throws SQLException {
		if (partitioned) {
			String sql = "SELECT MIN(TABLE_ID) FROM " + innodbTablesTable() + " WHERE LOWER(NAME) LIKE ? ESCAPE '!'";
			try (PreparedStatement statement = connection.prepareStatement(sql)) {
				statement.setString(1, like(name.toLowerCase(Locale.ROOT)) + "#p#%");
				try (ResultSet rs = statement.executeQuery()) {
					if (!rs.next()) {
						return null;
					}
					long id = rs.getLong(1);
					return rs.wasNull() ? null : id;
				}
			}
		}
		boolean isPartition = name.contains("#p#") || name.contains("#P#");
		String sql = isPartition ? "SELECT TABLE_ID FROM " + innodbTablesTable() + " WHERE LOWER(NAME) = ?"
				: "SELECT TABLE_ID FROM " + innodbTablesTable() + " WHERE NAME = ?";
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, isPartition ? name.toLowerCase(Locale.ROOT) : name);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				long id = rs.getLong(1);
				return rs.wasNull() ? null : id;
			}
		}
	}

	/**
	 * MariaDB does not have {@code information_schema.VIEW_TABLE_USAGE}. Inspects
	 * {@code information_schema.VIEWS.VIEW_DEFINITION} where MariaDB canonicalizes
	 * referenced tables as {@code `schema`.`table`}.
	 */
	@Override
	protected List<String> viewsUsingTable(Connection connection, String schemaName, String tableName)
			throws SQLException {
		List<String> views = new ArrayList<>();
		Pattern pattern = Pattern
				.compile("(?i)`" + Pattern.quote(schemaName) + "`\\s*\\.\\s*`" + Pattern.quote(tableName) + "`");
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT TABLE_SCHEMA, TABLE_NAME, VIEW_DEFINITION FROM information_schema.VIEWS"
						+ " WHERE VIEW_DEFINITION LIKE ? ESCAPE '!'")) {
			statement.setString(1, "%`" + like(tableName) + "`%");
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String definition = rs.getString(3);
					if (definition != null && pattern.matcher(definition).find()) {
						views.add(rs.getString(1) + "." + rs.getString(2));
					}
				}
			}
		}
		return views;
	}

	@Override
	public FailureKind classify(SQLException e) {
		if (e.getErrorCode() == ER_STATEMENT_TIMEOUT) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return super.classify(e);
	}
}
