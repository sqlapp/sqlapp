package dev.sqlapp.data.db.dialect.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;

/** General tablespace growth metadata from MySQL 8.0.23. */
public class MySqlTableSpace8023Reader extends MySqlTableSpace8013Reader {
	public MySqlTableSpace8023Reader(Dialect dialect) { super(dialect); }
	@Override protected String autoextendColumn() { return "s.AUTOEXTEND_SIZE"; }
}
