/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver;

import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.sqlserver.sql.AzureSqlDatabaseSqlFactoryRegistry;

/** Azure SQL Database (EngineEdition 5), preserving the existing 2022 baseline. */
public final class AzureSqlDatabase extends SqlServer2022 {
	private static final long serialVersionUID = 1L;

	/** Explicit offline selection when no live EngineEdition is available. */
	public AzureSqlDatabase() {
		super(() -> DialectHolder.defaultDialect2025);
	}

	@Override
	public String getProductName() {
		return "Azure SQL Database";
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new AzureSqlDatabaseSqlFactoryRegistry(this);
	}
}
