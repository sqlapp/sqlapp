/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory.DetachMode;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences.Definition;

/** Caller-guaranteed quiescence replaces table exclusion locks, including recovery. */
public final class TiDbQuiescentPartitionApplySupport extends TiDbPartitionApplySupport {
	private final Map<Connection, Integer> detachTimeouts = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
	public TiDbQuiescentPartitionApplySupport(String clusterId) { super(clusterId); }
	@Override
	public Map<String, String> setSessionTimeouts(Connection connection, Duration lockTimeout, Duration statementTimeout) throws SQLException {
		var saved = super.setSessionTimeouts(connection, lockTimeout, statementTimeout);
		detachTimeouts.put(connection, queryTimeoutSeconds(statementTimeout));
		return saved;
	}
	@Override
	public void runEnded(Connection connection) throws SQLException {
		detachTimeouts.remove(connection);
		super.runEnded(connection);
	}
	@Override
	protected boolean hasExternalWriteQuiescence() { return true; }
	private static String quote(String name) { return "`" + name.replace("`", "``") + "`"; }
	private static String qualified(String schema, String table) { return quote(schema) + "." + quote(table); }

	@Override
	public TableIdentity resolveTable(Connection connection, String schema, String name) throws SQLException {
		try (var statement = connection.prepareStatement("SELECT TIDB_TABLE_ID,TABLE_SCHEMA,TABLE_NAME FROM information_schema.TABLES"
				+ " WHERE TABLE_SCHEMA=? AND TABLE_NAME=? AND TABLE_TYPE='BASE TABLE'")) {
			statement.setString(1, schema); statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) return null;
				long id = rows.getLong(1);
				if (rows.wasNull() || id <= 0) throw new SQLException("TiDB table has no usable physical ID; cannot verify identity");
				return new TableIdentity(id, rows.getString(2), rows.getString(3));
			}
		}
	}

	private Long partitionId(Connection connection, TableIdentity parent, String name) throws SQLException {
		try (var statement = connection.prepareStatement("SELECT TIDB_PARTITION_ID FROM information_schema.PARTITIONS"
				+ " WHERE TABLE_SCHEMA=? AND TABLE_NAME=? AND PARTITION_NAME=?")) {
			statement.setString(1, parent.schemaName()); statement.setString(2, parent.tableName()); statement.setString(3, name);
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) return null;
				long id = rows.getLong(1);
				if (rows.wasNull() || id <= 0) throw new SQLException("TiDB partition has no usable physical ID; cannot verify identity");
				return id;
			}
		}
	}

	@Override
	public PartitionState partitionState(Connection connection, TableIdentity parent, String schema, String name) throws SQLException {
		if (schema == null || !schema.equals(parent.schemaName())) return PartitionState.missing();
		Long partition = partitionId(connection, parent, name);
		var table = resolveTable(connection, schema, name);
		if (partition != null) return new PartitionState(table == null ? partition : Math.min(partition, table.id()),
				table == null ? PartitionState.Kind.ATTACHED : PartitionState.Kind.DETACH_PENDING);
		if (table == null) return PartitionState.missing();
		return new PartitionState(table.id(), Boolean.TRUE.equals(tablePartitioned(connection, schema, name))
				? PartitionState.Kind.NOT_ORDINARY : PartitionState.Kind.DETACHED);
	}
	@Override
	public List<String> pendingDetaches(Connection connection, TableIdentity parent) throws SQLException {
		var result = new ArrayList<String>();
		try (var statement = connection.prepareStatement("SELECT p.PARTITION_NAME FROM information_schema.PARTITIONS p"
				+ " JOIN information_schema.TABLES t ON t.TABLE_SCHEMA=p.TABLE_SCHEMA AND t.TABLE_NAME=p.PARTITION_NAME"
				+ " WHERE p.TABLE_SCHEMA=? AND p.TABLE_NAME=? AND t.TABLE_TYPE='BASE TABLE' ORDER BY p.PARTITION_ORDINAL_POSITION")) {
			statement.setString(1, parent.schemaName()); statement.setString(2, parent.tableName());
			try (var rows = statement.executeQuery()) { while (rows.next()) result.add(parent.schemaName() + "." + rows.getString(1)); }
		}
		return result;
	}
	@Override
	public PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent, String schema) throws SQLException {
		var base = super.checkDetachPermissions(connection, parent, schema);
		if (base.result() != PermissionCheck.Result.GRANTED) return base;
		for (String privilege : List.of("SELECT", "CREATE", "INSERT"))
			if (!hasSchemaPrivilege(connection, parent.schemaName(), privilege))
				return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "TiDB externally quiescent detach requires " + privilege + " on the database");
		return PermissionCheck.granted();
	}
	@Override
	public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action, PlannedPartition expiry,
			Duration lockTimeout, Duration statementTimeout, List<String> executed) throws SQLException {
		if (action == PartitionExpiry.Action.DETACH || action == PartitionExpiry.Action.FINALIZE) executeDetach(connection, parent, expiry, executed);
		else super.executeExpiry(connection, parent, action, expiry, lockTimeout, statementTimeout, executed);
	}
	@Override
	public void executeDetach(Connection connection, TableIdentity parent, PlannedPartition detach, List<String> executed) throws SQLException {
		int timeout = detachTimeouts.getOrDefault(connection, 0);
		if (!connection.getAutoCommit()) throw new SQLException("TiDB detach requires auto-commit; each DDL commits independently");
		var actualParent = resolveTable(connection, parent.schemaName(), parent.tableName());
		if (actualParent == null || actualParent.id() != parent.id()) throw new SQLException("TiDB parent identity changed; review again");
		boolean recovery = !detach.sql().isEmpty() && detach.sql().getFirst().getSqlText().endsWith("/* finalize recorded detach */");
		var expected = new TiDbPartitionDdlFactory(true).detachPartition(
				new Table(parent.tableName()).setSchemaName(parent.schemaName()), new Table(detach.name()),
				recovery ? DetachMode.FINALIZE : DetachMode.NORMAL);
		if (!expected.stream().map(s -> s.getSqlText()).toList().equals(detach.sql().stream().map(s -> s.getSqlText()).toList()))
			throw new SQLException("TiDB detach SQL does not match the reviewed operation");
		String name = detach.name(), table = qualified(parent.schemaName(), name);
		Long partition = partitionId(connection, parent, name);
		var scratch = resolveTable(connection, parent.schemaName(), name);
		if (partition == null) {
			if (recovery && scratch != null && Boolean.FALSE.equals(tablePartitioned(connection, parent.schemaName(), name))) return;
			throw new SQLException("TiDB partition is missing; inspect the recorded detach before retrying");
		}
		if (!recovery && scratch != null) throw new SQLException("TiDB detach destination already exists; only recorded recovery may resume it");
		requireNoNullKeyRows(connection, parent, name);
		run(connection, expected.get(0), timeout, executed);
		if (scratch == null) run(connection, expected.get(1), timeout, executed);
		if (Boolean.TRUE.equals(tablePartitioned(connection, parent.schemaName(), name))) {
			if (count(connection, "SELECT COUNT(*) FROM " + table) != 0) throw new SQLException("TiDB detach scratch table is not empty");
			run(connection, expected.get(2), timeout, executed);
		}
		scratch = resolveTable(connection, parent.schemaName(), name);
		if (scratch == null) throw new SQLException("TiDB detach scratch table disappeared");
		long originalId = Math.min(partition, scratch.id());
		String partitionRows = "SELECT COUNT(*) FROM " + qualified(parent.schemaName(), parent.tableName()) + " PARTITION (" + quote(name) + ")";
		if (partition < scratch.id()) {
			if (count(connection, "SELECT COUNT(*) FROM " + table) != 0) throw new SQLException("TiDB detach scratch table has unexpected rows; nothing was exchanged");
			run(connection, expected.get(3), timeout, executed);
		} // Otherwise the original physical partition ID is already the detached table, even if both sides are empty.
		var exchanged = resolveTable(connection, parent.schemaName(), name);
		if (exchanged == null || exchanged.id() != originalId) throw new SQLException("TiDB exchanged-table physical ID is unexpected; inspect before recovery");
		if (count(connection, partitionRows) != 0) throw new SQLException("TiDB partition is not empty after exchange; inspect before recovery");
		run(connection, expected.get(4), timeout, executed);
	}
	@Override
	public Map<Long, TableState> tablesById(Connection connection, Collection<Long> ids) throws SQLException {
		var result = new LinkedHashMap<Long, TableState>();
		if (ids.isEmpty()) return result;
		String marks = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
		try (var statement = connection.prepareStatement("SELECT TIDB_TABLE_ID,TABLE_SCHEMA,TABLE_NAME,TABLE_TYPE,CREATE_OPTIONS,0 FROM information_schema.TABLES WHERE TIDB_TABLE_ID IN (" + marks + ")"
				+ " UNION ALL SELECT TIDB_PARTITION_ID,TABLE_SCHEMA,PARTITION_NAME,'BASE TABLE','',1 FROM information_schema.PARTITIONS WHERE PARTITION_NAME IS NOT NULL AND TIDB_PARTITION_ID IN (" + marks + ")")) {
			int index = 1; for (int pass = 0; pass < 2; pass++) for (Long id : ids) statement.setLong(index++, id);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String options = rows.getString(5);
					boolean partition = rows.getBoolean(6);
					boolean ordinary = "BASE TABLE".equals(rows.getString(4)) && (options == null || !options.toLowerCase(java.util.Locale.ROOT).contains("partitioned"));
					result.put(rows.getLong(1), new TableState(rows.getLong(1), rows.getString(2), rows.getString(3), ordinary, partition, false));
				}
			}
		}
		return result;
	}
	@Override
	public void lockTable(Connection connection, String schema, String table) throws SQLException {
		try (var statement = connection.createStatement()) { statement.execute(TiDbWriteQuiescence.ASSERTION_SQL); }
	}
	@Override
	protected List<String> viewsUsingTable(Connection connection, String schema, String table) throws SQLException {
		var result = new ArrayList<String>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT TABLE_SCHEMA,TABLE_NAME,VIEW_DEFINITION FROM information_schema.VIEWS")) {
			while (rows.next()) if (MigrationModelViewReferences.mentions(rows.getString(3), new Definition(schema, table, null), null,
					name -> name.toLowerCase(java.util.Locale.ROOT))) result.add(rows.getString(1) + "." + rows.getString(2));
		}
		return result;
	}
	@Override
	public PermissionCheck checkRetirePermissions(Connection connection, long id, String archiveSchema) throws SQLException {
		var table = tablesById(connection, List.of(id)).get(id);
		if (table == null || !table.isStandalone()) return new PermissionCheck(PermissionCheck.Result.DENIED, "TiDB detached table identity or type changed");
		var views = viewsUsingTable(connection, table.schemaName(), table.name());
		if (!views.isEmpty()) return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "TiDB cannot verify retirement dependencies for candidate views: " + views);
		for (String privilege : archiveSchema == null ? List.of("DROP", "SELECT") : List.of("ALTER", "DROP", "SELECT"))
			if (!hasPrivilege(connection, table.schemaName(), table.name(), privilege))
				return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "TiDB retirement requires " + privilege);
		if (archiveSchema != null) for (String privilege : List.of("CREATE", "INSERT"))
			if (!hasSchemaPrivilege(connection, archiveSchema, privilege)) return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "TiDB archive requires " + privilege);
		return PermissionCheck.granted();
	}
}
