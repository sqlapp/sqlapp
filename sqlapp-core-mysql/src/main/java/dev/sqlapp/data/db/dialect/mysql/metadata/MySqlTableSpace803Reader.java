package dev.sqlapp.data.db.dialect.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;

/** Renamed InnoDB catalogs from MySQL 8.0.3. */
public class MySqlTableSpace803Reader extends MySqlTableSpaceReader {
	public MySqlTableSpace803Reader(Dialect dialect) { super(dialect); }
	@Override protected String spacesCatalog() { return "INNODB_TABLESPACES"; }
	@Override protected String filesCatalog() { return "INNODB_DATAFILES"; }
}
