package dev.sqlapp.data.db.dialect.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;

/** General tablespace encryption metadata from MySQL 8.0.13. */
public class MySqlTableSpace8013Reader extends MySqlTableSpace803Reader {
	public MySqlTableSpace8013Reader(Dialect dialect) { super(dialect); }
	@Override protected String encryptionColumn() { return "s.ENCRYPTION"; }
}
