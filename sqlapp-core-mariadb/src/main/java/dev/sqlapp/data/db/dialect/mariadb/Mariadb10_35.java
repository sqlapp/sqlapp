/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

/** Package support introduced in MariaDB 10.3.5 (Oracle mode before 11.4). */
public class Mariadb10_35 extends Mariadb10_30 {
	private static final long serialVersionUID = 1L;
	protected Mariadb10_35(Supplier<Dialect> next) { super(next); }
	@Override public CatalogReader getCatalogReader() {
		return new dev.sqlapp.data.db.dialect.mariadb.metadata.MariadbCatalog10_35Reader(this);
	}
	@Override public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new dev.sqlapp.data.db.dialect.mariadb.sql.Mariadb10_35SqlFactoryRegistry(this);
	}
}
