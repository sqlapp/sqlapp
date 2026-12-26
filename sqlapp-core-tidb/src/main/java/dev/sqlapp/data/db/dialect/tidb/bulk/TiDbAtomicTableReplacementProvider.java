/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

/** Transactional DELETE/INSERT replacement; external write/DDL quiescence is mandatory. */
public final class TiDbAtomicTableReplacementProvider implements AtomicTableReplacementProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof TiDb75 && "TiDB".equals(dialect.getProductName());
	}
	@Override
	public void validate(Connection connection) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT @@SESSION.tidb_txn_mode,@@SESSION.foreign_key_checks,@@SESSION.tidb_batch_commit,@@SESSION.tidb_dml_batch_size")) {
			if (!rows.next() || !"pessimistic".equalsIgnoreCase(rows.getString(1)) || !rows.getBoolean(2))
				throw new IllegalArgumentException("TiDB staged replacement requires tidb_txn_mode=pessimistic and foreign_key_checks=ON");
			if (rows.getBoolean(3) || rows.getLong(4) != 0)
				throw new IllegalArgumentException("TiDB staged replacement requires tidb_batch_commit=OFF and tidb_dml_batch_size=0 to preserve transaction atomicity");
		}
	}
	@Override
	public List<String> lockSql(Dialect dialect, List<Table> tables) {
		TiDbWriteQuiescence.require(dialect);
		return List.of(TiDbWriteQuiescence.ASSERTION_SQL);
	}
	@Override
	public void validateTables(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) return;
		var selected = new java.util.HashSet<List<String>>();
		for (var table : tables) {
			if (table.getSchemaName() == null || table.getName() == null)
				throw new IllegalArgumentException("TiDB replacement requires resolved target schema and table names");
			selected.add(List.of(table.getSchemaName().toLowerCase(Locale.ROOT), table.getName().toLowerCase(Locale.ROOT)));
		}
		String conditions = String.join(" OR ", java.util.Collections.nCopies(tables.size(), "(TABLE_SCHEMA=? AND TABLE_NAME=?)"));
		try (var statement = connection.prepareStatement(
				"SELECT TABLE_SCHEMA,TABLE_NAME,TABLE_TYPE,ENGINE FROM information_schema.TABLES WHERE " + conditions)) {
			int index = 1;
			for (var table : tables) { statement.setString(index++, table.getSchemaName()); statement.setString(index++, table.getName()); }
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					if (!"BASE TABLE".equals(rows.getString(3)) || !"InnoDB".equalsIgnoreCase(rows.getString(4)))
						throw new IllegalArgumentException("TiDB staged replacement requires transactional base tables");
					selected.remove(List.of(rows.getString(1).toLowerCase(Locale.ROOT), rows.getString(2).toLowerCase(Locale.ROOT)));
				}
			}
		}
		if (!selected.isEmpty()) throw new IllegalArgumentException("TiDB replacement table metadata changed; review again");
	}
}
