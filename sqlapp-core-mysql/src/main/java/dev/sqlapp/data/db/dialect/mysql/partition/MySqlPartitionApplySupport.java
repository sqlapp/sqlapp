/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.partition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionRunRecorder;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

/**
 * Database operations of partition maintenance on MySQL 8.0 and later. See
 * {@code docs/development/partition-mysql.md}.
 * <ul>
 * <li>Run lock: a named lock ({@code GET_LOCK}). It belongs to the session, so
 * it is released when each transaction of the apply ends, and a lost connection
 * releases it.</li>
 * <li>Timeouts: {@code lock_wait_timeout} in whole seconds, rounded up, and
 * {@code max_execution_time} for queries; they are session settings, put back
 * at the end of the apply. MySQL has no statement timeout for DDL.</li>
 * <li>Identity: {@code @@server_uuid}, or the group of a Group Replication
 * member.</li>
 * <li>Parent identity: the database and table name (id 0). No id of a
 * partitioned table survives its maintenance: InnoDB gives each partition its
 * own {@code TABLE_ID}, and the partitions are added, split and dropped.</li>
 * <li>Partitions and detached tables: the InnoDB {@code TABLE_ID} of the
 * partition. {@code EXCHANGE PARTITION} swaps the ids, so the detached table
 * keeps the id of the partition, and {@code RENAME TABLE} keeps it too (checked
 * on 8.4). Reading {@code INNODB_TABLES} needs the {@code PROCESS} privilege,
 * so expiry needs it.</li>
 * </ul>
 */
public class MySqlPartitionApplySupport implements PartitionApplySupport {

	/** Prefix of the named locks; MySQL lock names have at most 64 characters. */
	static final String LOCK_PREFIX = "sqlapp:partition:";

	/**
	 * Session settings changed by {@link #setTimeouts}, by connection, to put back.
	 */
	private final Map<Connection, Map<String, String>> savedSettings = Collections
			.synchronizedMap(new IdentityHashMap<>());

	/** Named locks taken for the current transaction, by connection. */
	private final Map<Connection, Set<String>> heldLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Named locks taken for the session, by connection, released by
	 * {@link #unlockSession}.
	 */
	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/** Connections that hold {@code LOCK TABLES} until the transaction ends. */
	private final Set<Connection> tableLocks = Collections
			.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));

	/**
	 * JDBC query timeout of the statements of a detach, by connection, from
	 * {@link #setSessionTimeouts}.
	 */
	private final Map<Connection, Integer> detachTimeouts = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * {@code ER_SPECIFIC_ACCESS_DENIED_ERROR}: a privilege such as PROCESS is
	 * missing.
	 */
	static final int ER_SPECIFIC_ACCESS_DENIED = 1227;

	@Override
	public DatabaseIdentity identify(Connection connection) {
		try {
			String group = groupName(connection);
			if (group != null) {
				return new DatabaseIdentity("mysql-group:" + group, group, "mysql");
			}
			String uuid = queryString(connection, "SELECT @@server_uuid");
			return uuid == null ? DatabaseIdentity.UNKNOWN
					: new DatabaseIdentity("mysql-server:" + uuid, uuid, "mysql");
		} catch (SQLException e) {
			return DatabaseIdentity.UNKNOWN;
		}
	}

	/**
	 * @return the group name when the server is an online member of a Group
	 *         Replication group, otherwise {@code null}
	 */
	private static String groupName(Connection connection) {
		try {
			Integer members = queryInt(connection, "SELECT COUNT(*) FROM performance_schema.replication_group_members "
					+ "WHERE MEMBER_ID = @@server_uuid AND MEMBER_STATE = 'ONLINE'");
			if (members == null || members == 0) {
				return null;
			}
			String name = queryString(connection, "SELECT @@group_replication_group_name");
			return name == null || name.isEmpty() ? null : name;
		} catch (SQLException e) {
			return null;
		}
	}

	@Override
	public String applyProblem(Connection connection) throws SQLException {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		if (major < 8) {
			return "Partition maintenance needs MySQL 8.0 or later (atomic DDL): "
					+ connection.getMetaData().getDatabaseProductVersion();
		}
		return null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? "
						+ "AND TABLE_TYPE = 'BASE TABLE'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next() || rs.getLong(1) == 0) {
					return null;
				}
			}
		}
		// no id of a partitioned table lasts: see the class comment
		return new TableIdentity(0, schemaName, tableName);
	}

	@Override
	public EmptyTableCheck checkTableEmpty(Connection connection, String schemaName, String tableName)
			throws SQLException {
		String qualified = schemaName == null ? MySqlPartitionDdlFactory.quote(tableName)
				: MySqlPartitionDdlFactory.quote(schemaName) + "." + MySqlPartitionDdlFactory.quote(tableName);
		boolean hasRow;
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT 1 FROM " + qualified + " LIMIT 1")) {
			hasRow = rs.next();
		}
		if (!hasRow) {
			return EmptyTableCheck.ofEmpty();
		}
		Long approxRows = null;
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT TABLE_ROWS FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (rs.next()) {
					long rows = rs.getLong(1);
					if (!rs.wasNull()) {
						approxRows = rows;
					}
				}
			}
		}
		return EmptyTableCheck.notEmpty(approxRows);
	}

	/**
	 * @return the name as InnoDB writes it in {@code INNODB_TABLES.NAME}: letters,
	 *         digits and underscores as they are, other characters as {@code @} and
	 *         four hexadecimal digits
	 */
	protected static String innodbName(String name) {
		StringBuilder builder = new StringBuilder();
		name.codePoints().forEach(c -> {
			if (c < 128 && (Character.isLetterOrDigit(c) || c == '_')) {
				builder.appendCodePoint(c);
			} else {
				builder.append('@').append(String.format("%04x", c));
			}
		});
		return builder.toString();
	}

	protected static String like(String text) {
		return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
	}

	/**
	 * @return product label used in diagnostics and error messages
	 */
	protected String productLabel() {
		return "MySQL";
	}

	/**
	 * @return session variable name for statement timeout
	 */
	protected String statementTimeoutVariable() {
		return "max_execution_time";
	}

	/**
	 * Formats {@code statementTimeout} for {@code SET SESSION <var> = <value>}.
	 */
	protected String formatStatementTimeout(Duration statementTimeout) {
		return Long.toString(Math.max(1, statementTimeout.toMillis()));
	}

	/**
	 * @return whether a saved session setting value is safe to restore via SQL
	 */
	protected boolean isValidSettingValue(String value) {
		return value != null && value.matches("[0-9]+");
	}

	/**
	 * @return whether the restored session setting value matches the saved value
	 */
	protected boolean settingValuesEqual(String expected, String actual) {
		return expected.equals(actual);
	}

	/**
	 * @return the {@code information_schema} InnoDB tables catalog view name
	 */
	protected String innodbTablesTable() {
		return "information_schema.INNODB_TABLES";
	}

	/**
	 * @return the JDBC query timeout seconds saved for detach operations on this
	 *         connection
	 */
	protected int detachTimeoutSeconds(Connection connection) {
		return detachTimeouts.getOrDefault(connection, 0);
	}

	@Override
	public void setTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout)
			throws SQLException {
		String stmtVar = statementTimeoutVariable();
		if (!savedSettings.containsKey(connection)) {
			Map<String, String> saved = new LinkedHashMap<>();
			saved.put("lock_wait_timeout", queryString(connection, "SELECT @@SESSION.lock_wait_timeout"));
			saved.put(stmtVar, queryString(connection, "SELECT @@SESSION." + stmtVar));
			savedSettings.put(connection, saved);
		}
		try (Statement statement = connection.createStatement()) {
			if (lockTimeout != null) {
				statement.execute("SET SESSION lock_wait_timeout = " + seconds(lockTimeout));
			}
			if (statementTimeout != null) {
				statement.execute("SET SESSION " + stmtVar + " = " + formatStatementTimeout(statementTimeout));
			}
		}
	}

	/**
	 * {@code max_execution_time} limits only {@code SELECT}; the DDL that creates
	 * partitions is limited by the JDBC query timeout, which Connector/J enforces
	 * with {@code KILL QUERY}. A killed DDL statement is rolled back as a whole
	 * (atomic DDL, MySQL 8.0 and later).
	 */
	@Override
	public int queryTimeoutSeconds(Duration statementTimeout) {
		return statementTimeout == null ? 0 : (int) Math.min(Integer.MAX_VALUE, seconds(statementTimeout));
	}

	/**
	 * @return whole seconds, rounded up, at least 1: {@code lock_wait_timeout}
	 *         takes whole seconds only
	 */
	static long seconds(Duration duration) {
		long seconds = duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0);
		return Math.max(1, seconds);
	}

	@Override
	public void runEnded(Connection connection) throws SQLException {
		detachTimeouts.remove(connection);
		Map<String, String> saved = savedSettings.remove(connection);
		if (saved != null) {
			restoreSessionSettings(connection, saved);
		}
		release(connection, heldLocks);
		release(connection, sessionLocks);
	}

	@Override
	public void transactionEnded(Connection connection) throws SQLException {
		if (tableLocks.remove(connection)) {
			try (Statement statement = connection.createStatement()) {
				statement.execute("UNLOCK TABLES");
			}
		}
		release(connection, heldLocks);
	}

	private static void release(Connection connection, Map<Connection, Set<String>> locks) throws SQLException {
		Set<String> names = locks.remove(connection);
		if (names == null) {
			return;
		}
		for (String name : names) {
			try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
				statement.setString(1, name);
				statement.executeQuery().close();
			}
		}
	}

	@Override
	public boolean tryLock(Connection connection, TableIdentity parent) throws SQLException {
		return getLock(connection, parent, 0, heldLocks);
	}

	@Override
	public boolean lock(Connection connection, TableIdentity parent, Duration wait) throws SQLException {
		return getLock(connection, parent, wait == null ? 0 : seconds(wait), heldLocks);
	}

	/**
	 * The run lock for the steps of a detach outside a transaction: it is kept when
	 * a transaction ends, until {@link #unlockSession}.
	 */
	@Override
	public boolean tryLockSession(Connection connection, TableIdentity parent) throws SQLException {
		return getLock(connection, parent, 0, sessionLocks);
	}

	@Override
	public boolean unlockSession(Connection connection, TableIdentity parent) throws SQLException {
		String name = lockName(parent);
		Set<String> names = sessionLocks.get(connection);
		if (names == null || !names.remove(name)) {
			return false;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
			statement.setString(1, name);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getInt(1) == 1;
			}
		}
	}

	private boolean getLock(Connection connection, TableIdentity parent, long seconds,
			Map<Connection, Set<String>> locks) throws SQLException {
		String name = lockName(parent);
		// GET_LOCK counts: a name that the session holds is not taken twice
		for (Map<Connection, Set<String>> held : List.of(heldLocks, sessionLocks)) {
			Set<String> names = held.get(connection);
			if (names != null && names.contains(name)) {
				return true;
			}
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(?, ?)")) {
			statement.setString(1, name);
			statement.setLong(2, Math.max(minimumNamedLockWaitSeconds(), seconds));
			try (ResultSet rs = statement.executeQuery()) {
				boolean locked = rs.next() && rs.getInt(1) == 1;
				if (locked) {
					locks.computeIfAbsent(connection, c -> new LinkedHashSet<>()).add(name);
				}
				return locked;
			}
		}
	}

	/** Minimum GET_LOCK wait accepted by the engine; MySQL permits zero. */
	protected long minimumNamedLockWaitSeconds() {
		return 0;
	}

	/**
	 * @return {@code sqlapp:partition:} and a hash of the database and table names,
	 *         within the 64 characters of a MySQL lock name
	 */
	static String lockName(TableIdentity parent) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest
					.digest((parent.schemaName() + "\u0000" + parent.tableName()).getBytes(StandardCharsets.UTF_8));
			return LOCK_PREFIX + HexFormat.of().formatHex(hash).substring(0, 40);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout,
			Duration statementTimeout) throws SQLException {
		String stmtVar = statementTimeoutVariable();
		Map<String, String> saved = new LinkedHashMap<>();
		saved.put("lock_wait_timeout", queryString(connection, "SELECT @@SESSION.lock_wait_timeout"));
		saved.put(stmtVar, queryString(connection, "SELECT @@SESSION." + stmtVar));
		detachTimeouts.put(connection, queryTimeoutSeconds(statementTimeout));
		try (Statement statement = connection.createStatement()) {
			if (lockTimeout != null) {
				statement.execute("SET SESSION lock_wait_timeout = " + seconds(lockTimeout));
			}
			if (statementTimeout != null) {
				statement.execute("SET SESSION " + stmtVar + " = " + formatStatementTimeout(statementTimeout));
			}
		}
		return saved;
	}

	@Override
	public boolean restoreSessionSettings(Connection connection, Map<String, String> settings) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			for (Map.Entry<String, String> entry : settings.entrySet()) {
				if (isValidSettingValue(entry.getValue())) {
					statement.execute("SET SESSION " + entry.getKey() + " = " + entry.getValue());
				}
			}
		}
		for (Map.Entry<String, String> entry : settings.entrySet()) {
			if (entry.getValue() != null && !settingValuesEqual(entry.getValue(),
					queryString(connection, "SELECT @@SESSION." + entry.getKey()))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Checks the privileges for {@code ALTER TABLE ... ADD PARTITION} and
	 * {@code REORGANIZE PARTITION}: {@code ALTER} on the table, granted to the user
	 * directly on the table, its database or globally. Privileges given through
	 * roles are not seen and give {@code UNKNOWN}.
	 */
	@Override
	public PermissionCheck checkPermissions(Connection connection, TableIdentity parent, String partitionSchemaName)
			throws SQLException {
		if (partitionSchemaName != null && !partitionSchemaName.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED, "A " + productLabel()
					+ " partition is in the database of its table, not in " + partitionSchemaName);
		}
		return hasPrivilege(connection, parent.schemaName(), parent.tableName(), "ALTER") ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"The ALTER privilege on " + parent.schemaName() + "." + parent.tableName()
								+ " is not granted directly to the user (privileges through roles are not seen)");
	}

	/**
	 * Checks the privileges of a detach: {@code PROCESS}, to read the ids of the
	 * partitions in {@code INNODB_TABLES}; {@code ALTER}, {@code DROP},
	 * {@code INSERT} and {@code SELECT} on the table; {@code CREATE} and
	 * {@code LOCK TABLES} on its database. Privileges given through roles are not
	 * seen and give {@code UNKNOWN}.
	 */
	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent,
			String partitionSchemaName) throws SQLException {
		if (partitionSchemaName != null && !partitionSchemaName.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED, "A " + productLabel()
					+ " partition is in the database of its table, not in " + partitionSchemaName);
		}
		if (!isPlain(parent.schemaName()) || !isPlain(parent.tableName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED, plainNamesMessage());
		}
		List<String> missing = new ArrayList<>();
		if (!hasGlobalPrivilege(connection, "PROCESS")) {
			missing.add("PROCESS");
		}
		for (String privilege : List.of("ALTER", "DROP", "INSERT", "SELECT")) {
			if (!hasPrivilege(connection, parent.schemaName(), parent.tableName(), privilege)) {
				missing.add(privilege);
			}
		}
		for (String privilege : List.of("CREATE", "LOCK TABLES")) {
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
	public PermissionCheck checkExpiryPermissions(Connection connection, TableIdentity parent, PartitionPolicy policy,
			String partitionSchemaName) throws SQLException {
		if (policy == null || policy.expiry() == null
				|| policy.expiry().action() != PartitionExpiry.Action.DROP_PARTITION) {
			return checkDetachPermissions(connection, parent, partitionSchemaName);
		}
		if (partitionSchemaName != null && !partitionSchemaName.equals(parent.schemaName())) {
			return new PermissionCheck(PermissionCheck.Result.DENIED, "A " + productLabel()
					+ " partition is in the database of its table, not in " + partitionSchemaName);
		}
		List<String> missing = new ArrayList<>();
		for (String privilege : List.of("ALTER", "DROP")) {
			if (!hasPrivilege(connection, parent.schemaName(), parent.tableName(), privilege)) {
				missing.add(privilege);
			}
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"Dropping a partition from " + parent.schemaName() + "." + parent.tableName()
								+ " needs privileges that are not granted directly to the user: " + missing
								+ " (privileges through roles are not seen)");
	}

	@Override
	public String validateBeforeExpiry(Connection connection, TableIdentity parent, PartitionPolicy policy,
			PartitionPlan plan, PlannedPartition target) throws SQLException {
		if (policy == null || policy.expiry() == null
				|| policy.expiry().action() != PartitionExpiry.Action.DROP_PARTITION) {
			return null;
		}
		if (partitionNames(connection, parent.schemaName(), parent.tableName()).size() <= 1) {
			return "Cannot drop the only remaining partition " + target.name() + " on " + parent.schemaName() + "."
					+ parent.tableName();
		}
		try {
			requireNoNullKeyRows(connection, parent, target.name());
			return null;
		} catch (SQLException failure) {
			return failure.getMessage();
		}
	}

	@Override
	public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
			PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
			throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION) {
			PartitionApplySupport.super.executeExpiry(connection, parent, action, expiry, lockTimeout,
					statementTimeout, executed);
			return;
		}
		List<SqlOperation> sql = expiry.sql();
		if (sql.isEmpty()) {
			throw new SQLException("No SQL generated for " + productLabel() + " DROP_PARTITION of " + expiry.name(),
					"HY000");
		}
		int timeout = queryTimeoutSeconds(statementTimeout);
		if (!requireNoNullKeyRows(connection, parent, expiry.name())) {
			for (SqlOperation op : sql) {
				run(connection, op, timeout, executed);
			}
			return;
		}
		String lock = "LOCK TABLES " + MySqlPartitionDdlFactory.quote(parent.schemaName()) + "."
				+ MySqlPartitionDdlFactory.quote(parent.tableName()) + " WRITE";
		run(connection, new SqlOperation(lock, SqlType.LOCK), timeout, executed);
		try {
			requireNoNullKeyRows(connection, parent, expiry.name());
			for (SqlOperation op : sql) {
				run(connection, op, timeout, executed);
			}
		} finally {
			run(connection, new SqlOperation("UNLOCK TABLES", SqlType.LOCK), 0, executed);
		}
	}

	@Override
	public PartitionExpiryResult.Status verifyAutoExpiry(Connection connection, TableIdentity parent,
			PartitionExpiry.Action action, PartitionRunRecorder.DetachTarget target, boolean uncertain)
			throws SQLException {
		if (action != PartitionExpiry.Action.DROP_PARTITION || partitionExists(connection, parent, target.name())) {
			return PartitionExpiryResult.Status.NEEDS_REVIEW;
		}
		return uncertain ? PartitionExpiryResult.Status.VERIFIED_APPLIED : PartitionExpiryResult.Status.APPLIED;
	}

	/** Why names that InnoDB encodes are refused. */
	static final String PLAIN_NAMES = "Expiry on MySQL needs database, table and partition names of letters, digits, _ and $";

	protected String plainNamesMessage() {
		return "Expiry on " + productLabel() + " needs database, table and partition names of letters, digits, _ and $";
	}

	/**
	 * @return {@code true} for a name whose {@code INNODB_TABLES} form
	 *         {@link #innodbName} gives with certainty
	 */
	protected static boolean isPlain(String name) {
		return name != null && name.matches("[A-Za-z0-9_$]+");
	}

	protected void requirePlain(String... names) throws SQLException {
		for (String name : names) {
			if (!isPlain(name)) {
				throw new SQLException(plainNamesMessage() + ": " + name, "HY000");
			}
		}
	}

	/**
	 * The state of a partition and of the table with its name in the same database,
	 * which a detach creates:
	 * <ul>
	 * <li>partition, no table: {@code ATTACHED}, with the id of the partition</li>
	 * <li>partition and table: {@code DETACH_PENDING}, with the smaller of the two
	 * ids. The table was created after the partition, so the smaller id is that of
	 * the partition before the exchange and of the table after it.</li>
	 * <li>table only: {@code DETACHED}, with the id of the table, or
	 * {@code NOT_ORDINARY} when it is partitioned</li>
	 * </ul>
	 */
	/**
	 * The state of a partition and of the table with its name in the same database,
	 * which a detach creates:
	 * <ul>
	 * <li>partition, no table: {@code ATTACHED}, with the id of the partition</li>
	 * <li>partition and table: {@code DETACH_PENDING}, with the smaller of the two
	 * ids. The table was created after the partition, so the smaller id is that of
	 * the partition before the exchange and of the table after it.</li>
	 * <li>table only: {@code DETACHED}, with the id of the table, or
	 * {@code NOT_ORDINARY} when it is partitioned</li>
	 * </ul>
	 */
	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName,
			String tableName) throws SQLException {
		if (schemaName == null || !schemaName.equals(parent.schemaName())) {
			return PartitionState.missing();
		}
		requirePlain(parent.schemaName(), parent.tableName(), tableName);
		boolean partition = partitionExists(connection, parent, tableName);
		Boolean partitioned = tablePartitioned(connection, schemaName, tableName);
		Long partitionId = partition ? tryInnodbId(connection, partitionKey(parent, tableName), false) : null;
		Long tableId = partitioned != null
				? tryInnodbId(connection, innodbName(schemaName) + "/" + innodbName(tableName), partitioned)
				: null;
		if (partition && partitioned == null) {
			return new PartitionState(partitionId, PartitionState.Kind.ATTACHED);
		}
		if (partition) {
			Long id = partitionId == null || tableId == null ? null : Math.min(partitionId, tableId);
			return new PartitionState(id, PartitionState.Kind.DETACH_PENDING);
		}
		if (partitioned != null) {
			return new PartitionState(tableId,
					partitioned ? PartitionState.Kind.NOT_ORDINARY : PartitionState.Kind.DETACHED);
		}
		return PartitionState.missing();
	}

	/**
	 * @return the partitions of the table that have a table with their name in the
	 *         same database: a detach that started and did not finish
	 */
	@Override
	public List<String> pendingDetaches(Connection connection, TableIdentity parent) throws SQLException {
		Set<String> tables = new java.util.HashSet<>();
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = ?")) {
			statement.setString(1, parent.schemaName());
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					tables.add(rs.getString(1));
				}
			}
		}
		List<String> result = new ArrayList<>();
		for (String partition : partitionNames(connection, parent.schemaName(), parent.tableName())) {
			if (tables.contains(partition)) {
				result.add(parent.schemaName() + "." + partition);
			}
		}
		return result;
	}

	/**
	 * Runs the steps of a detach that are not done yet, checking the tables between
	 * them, so that an interrupted detach is finished by the next run:
	 * <ol>
	 * <li>the table with the name of the partition is created when it is missing,
	 * and its partitioning removed while it is partitioned and empty;</li>
	 * <li>under {@code LOCK TABLES} of both tables, the partition is exchanged when
	 * the table is empty (an interrupted run may have exchanged it already: then
	 * the table holds the rows and the partition is empty; both with rows stops the
	 * detach);</li>
	 * <li>the partition, now empty, is dropped, still under the lock, so no row
	 * written in the meantime is dropped with it.</li>
	 * </ol>
	 */
	@Override
	public void executeDetach(Connection connection, TableIdentity parent,
			dev.sqlapp.data.db.maintenance.partition.PlannedPartition detach, List<String> executed) throws SQLException {
		List<dev.sqlapp.data.db.sql.SqlOperation> sql = detach.sql();
		if (sql.size() != 6) {
			throw new SQLException("A MySQL detach has 6 statements, not " + sql.size(), "HY000");
		}
		String schema = parent.schemaName();
		String name = detach.name();
		requirePlain(schema, parent.tableName(), name);
		String table = MySqlPartitionDdlFactory.quote(schema) + "." + MySqlPartitionDdlFactory.quote(name);
		String partitionRows = "SELECT COUNT(*) FROM " + MySqlPartitionDdlFactory.quote(schema) + "."
				+ MySqlPartitionDdlFactory.quote(parent.tableName()) + " PARTITION ("
				+ MySqlPartitionDdlFactory.quote(name) + ")";
		int timeout = detachTimeouts.getOrDefault(connection, 0);
		boolean partition = partitionExists(connection, parent, name);
		Boolean partitioned = tablePartitioned(connection, schema, name);
		if (!partition) {
			if (Boolean.FALSE.equals(partitioned)) {
				// detached by an earlier run
				return;
			}
			throw new SQLException("The partition " + name + " is not found", "HY000");
		}
		// before anything changes, and again under LOCK TABLES before the exchange
		requireNoNullKeyRows(connection, parent, name);
		if (partitioned == null) {
			run(connection, sql.get(0), timeout, executed);
			partitioned = Boolean.TRUE;
		}
		if (partitioned) {
			if (count(connection, "SELECT COUNT(*) FROM " + table) != 0) {
				throw new SQLException("The table " + table + " is partitioned and has rows; it is not the empty table"
						+ " that the detach creates", "HY000");
			}
			run(connection, sql.get(1), timeout, executed);
		}
		run(connection, sql.get(2), timeout, executed);
		try {
			long inTable = count(connection, "SELECT COUNT(*) FROM " + table);
			if (inTable == 0) {
				// no other session writes while the tables are locked
				requireNoNullKeyRows(connection, parent, name);
				run(connection, sql.get(3), timeout, executed);
			} else if (count(connection, partitionRows) != 0) {
				throw new SQLException("Both the partition " + name + " and the table " + table
						+ " have rows; the detach is not finished automatically", "HY000");
			}
			// no other session writes while the tables are locked
			if (count(connection, partitionRows) != 0) {
				throw new SQLException("The partition " + name + " still has rows after the exchange", "HY000");
			}
			run(connection, sql.get(4), timeout, executed);
		} finally {
			run(connection, sql.get(5), 0, executed);
		}
	}

	/**
	 * Refuses to detach the lowest partition while it holds a row whose key column
	 * is {@code NULL}: MySQL keeps such rows in the lowest partition, but they are
	 * not expired. A date function key ({@code TO_DAYS}, {@code TO_SECONDS},
	 * {@code YEAR}, {@code EXTRACT(YEAR_MONTH ...)}) is also {@code NULL} for a
	 * zero or invalid date, so the lowest partition is always read for it. Other
	 * partitions, and a column key that is {@code NOT NULL}, are not read.
	 *
	 * @return {@code true} when rows were read, so that a check under a lock is
	 *         needed against rows written meanwhile
	 * @throws SQLException when the partition holds such a row, or it cannot be
	 *                      read
	 */
	protected boolean requireNoNullKeyRows(Connection connection, TableIdentity parent, String name)
			throws SQLException {
		List<String> names = partitionNames(connection, parent.schemaName(), parent.tableName());
		if (names.isEmpty() || !names.getFirst().equalsIgnoreCase(name)) {
			return false;
		}
		MySqlPartitionKeys.Key key = recognizeKey(connection, parent.schemaName(), parent.tableName());
		String column = key.column() == null ? null : key.column().getName();
		if (column == null) {
			throw new SQLException(
					"The partition key column of " + parent.schemaName() + "." + parent.tableName()
							+ " is not known, so the rows of the lowest partition " + name + " cannot be checked",
					"HY000");
		}
		String nullKey = nullKeyCondition(key);
		if (nullKey == null) {
			try (PreparedStatement statement = connection.prepareStatement(
					"SELECT IS_NULLABLE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?"
							+ " AND COLUMN_NAME = ?")) {
				statement.setString(1, parent.schemaName());
				statement.setString(2, parent.tableName());
				statement.setString(3, column);
				try (ResultSet rs = statement.executeQuery()) {
					if (rs.next() && "NO".equalsIgnoreCase(rs.getString(1))) {
						return false;
					}
				}
			}
			nullKey = MySqlPartitionDdlFactory.quote(column) + " IS NULL";
		}
		String sql = "SELECT COUNT(*) FROM (SELECT 1 FROM " + MySqlPartitionDdlFactory.quote(parent.schemaName()) + "."
				+ MySqlPartitionDdlFactory.quote(parent.tableName()) + " PARTITION ("
				+ MySqlPartitionDdlFactory.quote(name) + ") WHERE " + nullKey + " LIMIT 1) null_keys";
		if (count(connection, sql) != 0) {
			throw new SQLException("The lowest partition " + name + " of " + parent.schemaName() + "."
					+ parent.tableName() + " holds rows whose partition key is NULL (the column " + column
					+ " is NULL, or a zero or invalid date); they are not expired, so the partition is not detached."
					+ " Give those rows a key value or move them out of the table, then run again.", "HY000");
		}
		return true;
	}

	/**
	 * The condition of a row whose key is {@code NULL} although its column may not
	 * be: a date function of a {@code DATE} or {@code DATETIME} column gives
	 * {@code NULL} for a zero or invalid date, which a column declared
	 * {@code NOT NULL} can still hold under a lenient {@code sql_mode}.
	 *
	 * @return the condition, or {@code null} when the key is {@code NULL} only for
	 *         a {@code NULL} column
	 */
	static String nullKeyCondition(MySqlPartitionKeys.Key key) {
		return switch (key.function()) {
		case TO_DAYS, TO_SECONDS, YEAR, YEAR_MONTH -> {
			String function = switch (key.function()) {
			case YEAR_MONTH -> "EXTRACT(YEAR_MONTH FROM %s)";
			default -> key.function().name() + "(%s)";
			};
			yield "(" + function.formatted(MySqlPartitionDdlFactory.quote(key.column().getName())) + ") IS NULL";
		}
		default -> null;
		};
	}

	protected static void run(Connection connection, dev.sqlapp.data.db.sql.SqlOperation operation, int timeout,
			List<String> executed) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			if (timeout > 0) {
				statement.setQueryTimeout(timeout);
			}
			statement.execute(operation.getSqlText());
		}
		executed.add(operation.getSqlText());
	}

	protected static long count(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	protected static boolean partitionExists(Connection connection, TableIdentity parent, String name)
			throws SQLException {
		return partitionNames(connection, parent.schemaName(), parent.tableName()).stream()
				.anyMatch(n -> n.equalsIgnoreCase(name));
	}

	protected static List<String> partitionNames(Connection connection, String schemaName, String tableName)
			throws SQLException {
		List<String> names = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT PARTITION_NAME FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?"
						+ " AND PARTITION_NAME IS NOT NULL GROUP BY PARTITION_NAME ORDER BY MIN(PARTITION_ORDINAL_POSITION)")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		return names;
	}

	/**
	 * @return {@code null} when there is no base table of the name, otherwise
	 *         whether it is partitioned
	 */
	protected static Boolean tablePartitioned(Connection connection, String schemaName, String tableName)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT CREATE_OPTIONS FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?"
						+ " AND TABLE_TYPE = 'BASE TABLE'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				String options = rs.getString(1);
				return options != null && options.toLowerCase(java.util.Locale.ROOT).contains("partitioned");
			}
		}
	}

	protected String partitionKey(TableIdentity parent, String partition) {
		return innodbName(parent.schemaName()) + "/" + innodbName(parent.tableName()) + "#p#"
				+ innodbName(partition).toLowerCase(java.util.Locale.ROOT);
	}

	/**
	 * Reads the InnoDB {@code TABLE_ID}, returning {@code null} when the user lacks
	 * {@code PROCESS} (error 1227) — sufficient for {@code DROP_PARTITION}, while
	 * {@code DETACH} still requires {@code PROCESS} via
	 * {@link #checkDetachPermissions}.
	 */
	protected Long tryInnodbId(Connection connection, String name, boolean partitioned) throws SQLException {
		try {
			return innodbId(connection, name, partitioned);
		} catch (SQLException e) {
			if (e.getErrorCode() == ER_SPECIFIC_ACCESS_DENIED) {
				return null;
			}
			throw e;
		}
	}

	/**
	 * @param partitioned {@code true} for a partitioned table: the smallest id of
	 *                    its partitions
	 * @return the {@code TABLE_ID}, or {@code null}
	 */
	protected Long innodbId(Connection connection, String name, boolean partitioned) throws SQLException {
		String sql = partitioned ? "SELECT MIN(TABLE_ID) FROM " + innodbTablesTable() + " WHERE NAME LIKE ? ESCAPE '!'"
				: "SELECT TABLE_ID FROM " + innodbTablesTable() + " WHERE NAME = ?";
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, partitioned ? like(name) + "#p#%" : name);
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
	 * Reads tables by their InnoDB {@code TABLE_ID}; a partition is marked as one.
	 */
	@Override
	public Map<Long, TableState> tablesById(Connection connection, java.util.Collection<Long> ids) throws SQLException {
		Map<Long, TableState> result = new LinkedHashMap<>();
		if (ids.isEmpty()) {
			return result;
		}
		String marks = String.join(", ", java.util.Collections.nCopies(ids.size(), "?"));
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT TABLE_ID, NAME FROM " + innodbTablesTable() + " WHERE TABLE_ID IN (" + marks + ")")) {
			int i = 1;
			for (Long id : ids) {
				statement.setLong(i++, id);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String name = rs.getString(2);
					int slash = name.indexOf('/');
					String schema = fromInnodbName(name.substring(0, slash));
					String table = name.substring(slash + 1);
					boolean partition = table.contains("#p#") || table.contains("#P#");
					result.put(rs.getLong(1),
							new TableState(rs.getLong(1), schema, fromInnodbName(table), true, partition, false));
				}
			}
		}
		return result;
	}

	/** The reverse of {@link #innodbName}. */
	static String fromInnodbName(String name) {
		StringBuilder builder = new StringBuilder();
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (c == '@' && i + 4 < name.length() && name.substring(i + 1, i + 5).matches("[0-9a-f]{4}")) {
				builder.appendCodePoint(Integer.parseInt(name.substring(i + 1, i + 5), 16));
				i += 4;
			} else {
				builder.append(c);
			}
		}
		return builder.toString();
	}

	/**
	 * A table moves to another database with {@code RENAME TABLE} when the database
	 * exists, no table there has its name, and it has no triggers, which MySQL does
	 * not move to another database.
	 */
	@Override
	public ArchiveCheck checkArchive(Connection connection, long tableId, String schemaName) throws SQLException {
		TableState state = tablesById(connection, List.of(tableId)).get(tableId);
		boolean exists;
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?")) {
			statement.setString(1, schemaName);
			try (ResultSet rs = statement.executeQuery()) {
				exists = rs.next() && rs.getLong(1) > 0;
			}
		}
		List<String> conflicts = new ArrayList<>();
		if (state != null) {
			if (tablePartitioned(connection, schemaName, state.name()) != null) {
				conflicts.add("table " + state.name());
			}
			try (PreparedStatement statement = connection.prepareStatement(
					"SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE EVENT_OBJECT_SCHEMA = ?"
							+ " AND EVENT_OBJECT_TABLE = ?")) {
				statement.setString(1, state.schemaName());
				statement.setString(2, state.name());
				try (ResultSet rs = statement.executeQuery()) {
					while (rs.next()) {
						conflicts.add(
								"trigger " + rs.getString(1) + " (MySQL does not move triggers to another database)");
					}
				}
			}
		}
		return new ArchiveCheck(exists, conflicts);
	}

	/** {@code LOCK TABLES ... WRITE}, released when the transaction ends. */
	@Override
	public void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("LOCK TABLES " + MySqlPartitionDdlFactory.quote(schemaName) + "."
					+ MySqlPartitionDdlFactory.quote(tableName) + " WRITE");
		}
		tableLocks.add(connection);
	}

	protected List<String> viewsUsingTable(Connection connection, String schemaName, String tableName)
			throws SQLException {
		List<String> views = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT VIEW_SCHEMA, VIEW_NAME FROM information_schema.VIEW_TABLE_USAGE WHERE TABLE_SCHEMA = ?"
						+ " AND TABLE_NAME = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					views.add(rs.getString(1) + "." + rs.getString(2));
				}
			}
		}
		return views;
	}

	/**
	 * Checks a move or a drop: no view uses the table (MySQL keeps such a view and
	 * it fails afterwards), and the privileges, granted directly: {@code DROP},
	 * {@code SELECT} and {@code LOCK TABLES} on the table, and for a move
	 * {@code ALTER} on it and {@code CREATE} and {@code INSERT} on the archive
	 * database.
	 */
	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		TableState state = tablesById(connection, List.of(tableId)).get(tableId);
		if (state == null) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "The table " + tableId + " is not found");
		}
		List<String> views;
		try {
			views = viewsUsingTable(connection, state.schemaName(), state.name());
		} catch (SQLException e) {
			return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "The views that use " + state.schemaName() + "."
					+ state.name() + " cannot be read: " + e.getMessage());
		}
		if (!views.isEmpty()) {
			return new PermissionCheck(PermissionCheck.Result.DENIED,
					"Views use " + state.schemaName() + "." + state.name() + ": " + views);
		}
		List<String> missing = new ArrayList<>();
		List<String> onTable = archiveSchemaName == null ? List.of("DROP", "SELECT")
				: List.of("ALTER", "DROP", "SELECT");
		for (String privilege : onTable) {
			if (!hasPrivilege(connection, state.schemaName(), state.name(), privilege)) {
				missing.add(privilege);
			}
		}
		if (!hasSchemaPrivilege(connection, state.schemaName(), "LOCK TABLES")) {
			missing.add("LOCK TABLES on " + state.schemaName());
		}
		if (archiveSchemaName != null) {
			for (String privilege : List.of("CREATE", "INSERT")) {
				if (!hasSchemaPrivilege(connection, archiveSchemaName, privilege)) {
					missing.add(privilege + " on " + archiveSchemaName);
				}
			}
		}
		return missing.isEmpty() ? PermissionCheck.granted()
				: new PermissionCheck(PermissionCheck.Result.UNKNOWN,
						"Privileges that are not granted directly to the user: " + missing
								+ " (privileges through roles are not seen)");
	}

	protected static boolean hasGlobalPrivilege(Connection connection, String privilege) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?")) {
			statement.setString(1, grantee(connection));
			statement.setString(2, privilege);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getLong(1) > 0;
			}
		}
	}

	protected static boolean hasSchemaPrivilege(Connection connection, String schemaName, String privilege)
			throws SQLException {
		if (hasGlobalPrivilege(connection, privilege)) {
			return true;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?"
						+ " AND TABLE_SCHEMA = ?")) {
			statement.setString(1, grantee(connection));
			statement.setString(2, privilege);
			statement.setString(3, schemaName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getLong(1) > 0;
			}
		}
	}

	protected static boolean hasPrivilege(Connection connection, String schemaName, String tableName, String privilege)
			throws SQLException {
		String sql = "SELECT (SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?)"
				+ " + (SELECT COUNT(*) FROM information_schema.SCHEMA_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?"
				+ " AND TABLE_SCHEMA = ?)"
				+ " + (SELECT COUNT(*) FROM information_schema.TABLE_PRIVILEGES WHERE GRANTEE = ? AND PRIVILEGE_TYPE = ?"
				+ " AND TABLE_SCHEMA = ? AND TABLE_NAME = ?)";
		String grantee = grantee(connection);
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, grantee);
			statement.setString(2, privilege);
			statement.setString(3, grantee);
			statement.setString(4, privilege);
			statement.setString(5, schemaName);
			statement.setString(6, grantee);
			statement.setString(7, privilege);
			statement.setString(8, schemaName);
			statement.setString(9, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() && rs.getLong(1) > 0;
			}
		}
	}

	/**
	 * @return {@code 'user'@'host'} of {@code CURRENT_USER()}, as the privilege
	 *         tables of {@code information_schema} name the grantee
	 */
	private static String grantee(Connection connection) throws SQLException {
		String user = queryString(connection, "SELECT CURRENT_USER()");
		int at = user == null ? -1 : user.lastIndexOf('@');
		if (at < 0) {
			return "''";
		}
		return "'" + user.substring(0, at) + "'@'" + user.substring(at + 1) + "'";
	}

	@Override
	public Instant currentTime(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT UTC_TIMESTAMP(6)");
				ResultSet rs = statement.executeQuery()) {
			rs.next();
			return rs.getObject(1, LocalDateTime.class).toInstant(ZoneOffset.UTC);
		}
	}

	/**
	 * Resolves an expression key from {@code information_schema}: the method and
	 * expression of the partitioning and the type of the column.
	 */
	@Override
	public PartitionKey resolveKey(Connection connection, String schemaName, String tableName) throws SQLException {
		return recognizeKey(connection, schemaName, tableName).toPartitionKey();
	}

	/** Reads the key of the table as MySQL gives it, with its column. */
	private static MySqlPartitionKeys.Key recognizeKey(Connection connection, String schemaName, String tableName)
			throws SQLException {
		Table table = new Table(tableName);
		table.setSchemaName(schemaName);
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT PARTITION_METHOD, PARTITION_EXPRESSION, SUBPARTITION_METHOD FROM information_schema.PARTITIONS"
						+ " WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND PARTITION_NAME IS NOT NULL"
						+ " ORDER BY PARTITION_ORDINAL_POSITION LIMIT 1")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				if (!rs.next()) {
					throw new PartitionKey.UnsupportedKeyException("the table is not partitioned");
				}
				table.toPartitioning();
				table.getPartitioning().setPartitioningType(PartitioningType.parse(rs.getString(1)));
				table.getPartitioning().setSubPartitioningType(PartitioningType.parse(rs.getString(3)));
				// as the metadata reader does: the columns of RANGE COLUMNS come quoted
				String expression = rs.getString(2);
				dev.sqlapp.data.db.dialect.mysql.metadata.MySqlTableReader.addKeyElements(table.getPartitioning(),
						expression == null ? "" : expression, expression == null ? "" : expression.replace("`", ""));
			}
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					Column column = new Column(rs.getString(1));
					column.setDataTypeName(rs.getString(2));
					table.getColumns().add(column);
				}
			}
		}
		return MySqlPartitionKeys.recognize(table, true);
	}

	@Override
	public FailureKind classify(SQLException e) {
		int code = e.getErrorCode();
		if (code == 1205) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == 3024 || code == 1317 || code == 1028) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (e instanceof java.sql.SQLTimeoutException) {
			// the JDBC query timeout of the driver
			return FailureKind.STATEMENT_TIMEOUT;
		}
		String state = e.getSQLState();
		if (state != null && state.startsWith("08")) {
			return FailureKind.CONNECTION;
		}
		if (state == null && code == 0) {
			return FailureKind.OTHER;
		}
		return FailureKind.DDL_ERROR;
	}

	protected static String queryString(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	protected static Integer queryInt(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getInt(1) : null;
		}
	}
}
