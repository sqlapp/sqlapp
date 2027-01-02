/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;
import java.util.Set;
import java.util.TreeSet;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.vertica.Vertica90;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

/**
 * Replaces the rows of tables with DELETE and INSERT in one transaction, under
 * exclusive table locks. Queries of other sessions are not blocked and see the
 * old rows until the commit.
 */
public final class VerticaAtomicTableReplacementProvider implements AtomicTableReplacementProvider {

	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Vertica90;
	}

	@Override
	public void validate(Connection connection) throws SQLException {
		if (!connection.getMetaData().supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE)) {
			throw new SQLException("Vertica staged replacement requires SERIALIZABLE transactions");
		}
	}

	/**
	 * Vertica creates the default projections of a table with the first INSERT, in a
	 * transaction of its own, which an exclusive lock would block until the lock
	 * timeout. An INSERT without rows therefore creates them before the locks.
	 */
	@Override
	public List<String> lockSql(Dialect dialect, List<Table> tables) {
		List<String> names = tables.stream()
				.map(table -> quote(table.getSchemaName()) + "." + quote(table.getName())).distinct().sorted().toList();
		return Stream.concat(names.stream().map(name -> "INSERT INTO " + name + " SELECT * FROM " + name + " WHERE FALSE"),
				names.stream().map(name -> "LOCK TABLE " + name + " IN EXCLUSIVE MODE")).toList();
	}

	/** DELETE takes no alias in Vertica. */
	@Override
	public String deleteFrom(String table, String alias) {
		return "DELETE FROM " + table;
	}

	@Override
	public String deleteQualifier(String table, String alias) {
		return table;
	}

	private static String quote(String name) {
		if (name == null || name.isBlank() || name.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("Vertica staged replacement requires resolved table names: " + name);
		}
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	/** The reason why a table cannot be replaced, or null. */
	private static final String PROBLEM = "CASE WHEN t.is_temp_table THEN 'it is a temporary table' "
			+ "WHEN t.is_flextable THEN 'it is a flex table' "
			+ "WHEN t.table_definition <> '' THEN 'it is an external table' "
			+ "WHEN i.table_id IS NOT NULL THEN 'it has an IDENTITY column, which accepts no values' "
			+ "WHEN p.table_name IS NOT NULL THEN 'it has an enabled access policy' END";

	/** Checks all tables with one query. */
	@Override
	public void validateTables(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return;
		}
		Set<List<String>> selected = new HashSet<>();
		for (Table table : tables) {
			quote(table.getSchemaName());
			quote(table.getName());
			selected.add(List.of(table.getSchemaName(), table.getName()));
		}
		Set<String> problems = new TreeSet<>();
		List<List<String>> names = List.copyOf(selected);
		try (var query = connection.prepareStatement("SELECT t.table_schema, t.table_name, " + PROBLEM
				+ " FROM v_catalog.tables t"
				+ " LEFT JOIN (SELECT DISTINCT table_id FROM v_catalog.columns WHERE is_identity) i"
				+ " ON i.table_id = t.table_id"
				+ " LEFT JOIN (SELECT DISTINCT table_name FROM v_catalog.access_policy"
				+ " WHERE is_policy_enabled ILIKE 'enabled%') p"
				+ " ON p.table_name = t.table_schema || '.' || t.table_name WHERE "
				+ String.join(" OR ", Collections.nCopies(names.size(), "(t.table_schema = ? AND t.table_name = ?)")))) {
			int index = 1;
			for (List<String> name : names) {
				query.setString(index++, name.get(0));
				query.setString(index++, name.get(1));
			}
			try (var rows = query.executeQuery()) {
				while (rows.next()) {
					selected.remove(List.of(rows.getString(1), rows.getString(2)));
					if (rows.getString(3) != null) {
						problems.add(rows.getString(1) + "." + rows.getString(2) + ": " + rows.getString(3));
					}
				}
			}
		}
		for (List<String> name : selected) {
			problems.add(name.get(0) + "." + name.get(1) + ": it is not a table of the catalog, or the user cannot see it");
		}
		if (!problems.isEmpty()) {
			throw new IllegalArgumentException(
					"Vertica staged replacement cannot replace the rows of " + String.join(", ", problems));
		}
	}
}
