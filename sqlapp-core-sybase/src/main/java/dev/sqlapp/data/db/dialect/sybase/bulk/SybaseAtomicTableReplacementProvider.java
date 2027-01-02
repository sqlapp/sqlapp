/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sybase.Sybase15_7;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

/**
 * Replaces the rows of tables with DELETE and INSERT in one transaction, under
 * exclusive table locks. Queries of other sessions wait for the commit, except
 * those with isolation level 0, which see the change in progress.
 */
public final class SybaseAtomicTableReplacementProvider implements AtomicTableReplacementProvider {

	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Sybase15_7;
	}

	@Override
	public void validate(Connection connection) throws SQLException {
		if (!connection.getMetaData().supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE)) {
			throw new SQLException("SAP ASE staged replacement requires SERIALIZABLE transactions");
		}
	}

	@Override
	public List<String> lockSql(Dialect dialect, List<Table> tables) {
		return tables.stream().map(
				table -> "LOCK TABLE " + quote(table.getSchemaName()) + "." + quote(table.getName()) + " IN EXCLUSIVE MODE")
				.distinct().sorted().toList();
	}

	/** The catalog procedures, which JDBC drivers call, refuse to run in a transaction. */
	@Override
	public boolean readsMetadataInTransaction() {
		return false;
	}

	/** SAP ASE takes an alias only in a second FROM clause. */
	@Override
	public String deleteFrom(String table, String alias) {
		return "DELETE " + table + " FROM " + table + " " + alias;
	}

	private static String quote(String name) {
		if (name == null || name.isBlank() || name.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("SAP ASE staged replacement requires resolved table names: " + name);
		}
		return "[" + name.replace("]", "]]") + "]";
	}

	/**
	 * The reason why a table cannot be replaced, or null. A trigger names its table
	 * in {@code deltrig}, whatever statements it fires for.
	 */
	private static final String PROBLEM = "CASE WHEN o.type <> 'U' THEN 'it is not an ordinary table' "
			+ "WHEN o.sysstat2 & 1024 <> 0 THEN 'it is a proxy table' "
			+ "WHEN EXISTS (SELECT 1 FROM sysobjects r WHERE r.type = 'TR' AND r.deltrig = o.id) "
			+ "THEN 'it has a trigger' "
			+ "WHEN EXISTS (SELECT 1 FROM syscolumns c WHERE c.id = o.id AND c.status2 & 16 <> 0) "
			+ "THEN 'it has a computed column' "
			+ "WHEN EXISTS (SELECT 1 FROM syscolumns c WHERE c.id = o.id AND c.usertype = 80) "
			+ "THEN 'it has a timestamp column' "
			+ "WHEN EXISTS (SELECT 1 FROM syscolumns c WHERE c.id = o.id AND c.accessrule IS NOT NULL) "
			+ "THEN 'it has an access rule' END";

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
		try (var query = connection.prepareStatement("SELECT u.name, o.name, " + PROBLEM
				+ " FROM sysobjects o JOIN sysusers u ON u.uid = o.uid WHERE o.type IN ('U', 'V', 'S') AND ("
				+ String.join(" OR ", Collections.nCopies(names.size(), "(u.name = ? AND o.name = ?)")) + ")")) {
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
			problems.add(name.get(0) + "." + name.get(1) + ": it was not found; use the names of the catalog");
		}
		if (!problems.isEmpty()) {
			throw new IllegalArgumentException(
					"SAP ASE staged replacement cannot replace the rows of " + String.join(", ", problems));
		}
	}
}
