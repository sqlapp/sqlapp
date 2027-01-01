/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableSpace;

/** Target-specific filegroup no-ops, including migration from another dialect. */
public class AzureSqlDatabaseSqlFactoryRegistry extends SqlServer2022SqlFactoryRegistry {
	public AzureSqlDatabaseSqlFactoryRegistry(Dialect dialect) { super(dialect); }

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(dev.sqlapp.data.schemas.PublicDbLink.class, SqlType.DROP, AzureSqlDatabaseUnsupportedLinkedServerFactory.class);
		registerSqlFactory(TableSpace.class, SqlType.CREATE, AzureSqlDatabaseTableSpaceFactory.class);
		registerSqlFactory(TableSpace.class, SqlType.DROP, AzureSqlDatabaseTableSpaceFactory.class);
	}
}
