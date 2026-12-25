/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.schemas.Table;

/** MySQL CREATE TABLE with the TiDB {@code SHARD_ROW_ID_BITS} table option. */
public class TiDbCreateTableFactory extends MySqlCreateTableFactory {
	@Override
	protected void addTableOption(final Table table, final MySqlSqlBuilder builder) {
		super.addTableOption(table, builder);
		final String bits = table.getSpecifics().get(TiDB.SHARD_ROW_ID_BITS);
		if (bits != null) {
			if (!bits.trim().matches("\\d{1,2}")) {
				throw new IllegalArgumentException(
						"Invalid TiDB " + TiDB.SHARD_ROW_ID_BITS + " '" + bits + "' of table " + table.getName());
			}
			builder.space().property(TiDB.SHARD_ROW_ID_BITS, Integer.valueOf(bits.trim()));
		}
	}
}
