/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.maintenance;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Explicit whole-table InnoDB rebuilds on MariaDB 10.5+. DATA_FREE is not
 * logical index fragmentation, so it is never used to select an operation.
 * Inventory uses two set-based queries, independent of the number of tables.
 * Before each mutation SHOW CREATE TABLE rules out session temporary shadows
 * (not visible in the TABLES catalog before 11.2); there is no bulk equivalent.
 * IDs are rechecked optimistically. The shared advisory run lock coordinates
 * sqlapp maintenance, not arbitrary external DDL. Pin one server and coordinate
 * external DDL through completion; this is not a compare-and-swap operation.
 */
public class MariadbIndexMaintenanceSupport implements IndexMaintenanceSupport {

	@Override
	public String policyProblem(IndexPolicy policy) {
		return policy.strategy() == IndexPolicy.Strategy.REBUILD ? null
				: "MariaDB does not expose logical index fragmentation; use strategy: REBUILD with explicit tables";
	}

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SELECT VERSION()")) {
			if (!rs.next() || !rs.getString(1).toLowerCase(Locale.ROOT).contains("mariadb")) {
				throw new SQLException("MariaDB index maintenance requires a MariaDB server");
			}
		}
		return new IndexEnvironment("MariaDB", connection.getMetaData().getDatabaseMajorVersion(),
				true, true, false, false, false, false, false);
	}

	@Override
	public String readPermissionProblem(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT TABLE_ID FROM information_schema.INNODB_SYS_TABLES LIMIT 1")) {
			return null;
		} catch (SQLException failure) {
			if (failure.getErrorCode() == 1227 || failure.getErrorCode() == 1142) {
				return "MariaDB index maintenance needs PROCESS to read InnoDB table identities: " + failure.getMessage();
			}
			throw failure;
		}
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return inventory(connection, List.of());
	}

	private List<TableIdentity> inventory(Connection connection, Collection<Long> requested) throws SQLException {
		Map<String, Long> ids = new HashMap<>();
		String filter = requested.isEmpty() ? "" : " WHERE TABLE_ID IN ("
				+ String.join(",", java.util.Collections.nCopies(requested.size(), "?")) + ")";
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT NAME, TABLE_ID FROM information_schema.INNODB_SYS_TABLES" + filter)) {
			int i = 1;
			for (Long id : requested) statement.setLong(i++, id);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) ids.put(rs.getString(1), rs.getLong(2));
			}
		}
		List<String> names = new ArrayList<>();
		if (!requested.isEmpty()) {
			for (String path : ids.keySet()) {
				String[] pair = path.split("/", -1);
				if (pair.length == 2 && !path.contains("#")) {
					names.add(decoded(pair[0]));
					names.add(decoded(pair[1]));
				}
			}
			if (names.isEmpty()) return List.of();
		}
		List<TableIdentity> result = new ArrayList<>();
		String tableFilter = names.isEmpty() ? "" : " AND (TABLE_SCHEMA, TABLE_NAME) IN ("
				+ String.join(",", java.util.Collections.nCopies(names.size() / 2, "(?,?)")) + ")";
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT TABLE_SCHEMA, TABLE_NAME, CREATE_OPTIONS FROM information_schema.TABLES "
				+ "WHERE ENGINE='InnoDB' AND TABLE_TYPE='BASE TABLE' "
				+ "AND TABLE_SCHEMA NOT IN ('mysql','information_schema','performance_schema','sys') "
				+ tableFilter + " ORDER BY TABLE_SCHEMA, TABLE_NAME")) {
			for (int i = 0; i < names.size(); i++) statement.setString(i + 1, names.get(i));
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					String schema = rs.getString(1), name = rs.getString(2);
					String options = rs.getString(3);
					if (options != null && options.toLowerCase(Locale.ROOT).contains("partitioned")) {
						continue;
					}
					Long id = ids.get(encoded(schema) + "/" + encoded(name));
					if (id != null) result.add(new TableIdentity(id, schema, name));
				}
			}
		}
		return List.copyOf(result);
	}

	@Override
	public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException {
		if (tableIds.isEmpty()) return List.of();
		List<IndexMeasurement> result = new ArrayList<>();
		for (TableIdentity table : inventory(connection, tableIds)) {
			if (tableIds.contains(table.id())) {
				// Not measured: report serializers emit null, never a fabricated zero metric.
				result.add(new IndexMeasurement(table.schemaName(), table.tableName(), table.id(), null, 0,
						IndexKind.TABLE, 1, 1, false, 0, 0, null, 1,
						false, false, false, false, false, false, null, null));
			}
		}
		if (result.size() != new java.util.HashSet<>(tableIds).size()) {
			throw new SQLException("An InnoDB table disappeared, changed identity or became unsupported; make a fresh plan");
		}
		return List.copyOf(result);
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) {
		// MariaDB checks effective ALTER privileges, including active roles, on execution.
		return null;
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		IndexMeasurement m = item.measurement();
		if (m.kind() != IndexKind.TABLE || item.action() != IndexPlanItem.Action.REBUILD || item.resumable()) {
			throw new IllegalArgumentException("MariaDB supports nonresumable whole-table rebuilds only");
		}
		return "ALTER TABLE " + quote(m.schemaName()) + "." + quote(m.tableName())
				+ " FORCE, ALGORITHM=INPLACE, LOCK=" + (item.online() ? "NONE" : "EXCLUSIVE");
	}

	@Override
	public void execute(Connection connection, Statement statement, IndexPlanItem item, String sql,
			java.time.Duration lockTimeout) throws SQLException {
		IndexMeasurement m = item.measurement();
		measure(connection, List.of(m.tableId()), IndexPolicy.ScanMode.LIMITED).stream()
				.filter(current -> current.schemaName().equals(m.schemaName()) && current.tableName().equals(m.tableName()))
				.findFirst().orElseThrow(() -> new SQLException("Table identity/name changed; make a fresh plan"));
		// Per-operation safety check, not an N+1 inventory read; old catalogs hide temporary shadows.
		try (Statement check = connection.createStatement(); ResultSet rs = check.executeQuery(
				"SET STATEMENT sql_quote_show_create=1, sql_mode='' FOR SHOW CREATE TABLE "
				+ quote(m.schemaName()) + "." + quote(m.tableName()))) {
			if (!rs.next() || !rs.getString(2).startsWith("CREATE TABLE ")) {
				throw new SQLException("Only permanent InnoDB tables can be rebuilt; temporary shadow detected");
			}
		}
		statement.execute(sql);
	}

	static String quote(String value) {
		if (value == null || value.isBlank() || value.indexOf(0) >= 0) throw new IllegalArgumentException("Invalid identifier");
		return "`" + value.replace("`", "``") + "`";
	}

	static String decoded(String value) {
		StringBuilder result = new StringBuilder();
		for (int i = 0; i < value.length(); i++) {
			if (value.charAt(i) == '@' && i + 4 < value.length()) {
				try {
					result.append((char) Integer.parseInt(value.substring(i + 1, i + 5), 16));
					i += 4;
				} catch (NumberFormatException malformed) {
					throw new IllegalArgumentException("Invalid InnoDB name: " + value, malformed);
				}
			} else result.append(value.charAt(i));
		}
		return result.toString();
	}

	static String encoded(String value) {
		StringBuilder result = new StringBuilder();
		value.codePoints().forEach(c -> {
			if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_') result.appendCodePoint(c);
			else result.append(String.format(Locale.ROOT, "@%04x", c));
		});
		return result.toString();
	}

	@Override
	public String reorganize(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("MariaDB has no index REORGANIZE in this workflow");
	}
	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("MariaDB has no resumable rebuild");
	}
	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("MariaDB has no resumable rebuild");
	}
	@Override
	public IndexMeasurement.PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}
}
