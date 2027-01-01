/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.schemas.Table;

/** MySQL CREATE TABLE with TiDB physical options. */
public class TiDbCreateTableFactory extends MySqlCreateTableFactory {
	@Override
	public java.util.List<dev.sqlapp.data.db.sql.SqlOperation> createSql(Table table) {
		var result = new java.util.ArrayList<>(super.createSql(table));
		result.addAll(TiDbTableOptions.tiFlash(getDialect(), table));
		return result;
	}

	@Override
	protected void addTableOption(Table table, MySqlSqlBuilder builder) {
		super.addTableOption(table, builder);
		TiDbTableOptions.append(getDialect(), table, builder);
	}
}
