/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.resolver;

import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.DialectHolder;

/** Explicit service identity for Schema XML and offline SQL generation. */
public class AzureSqlDatabaseDialectResolver extends ProductNameDialectResolver {
	public AzureSqlDatabaseDialectResolver() {
		super("Azure SQL Database", DialectHolder.defaultAzureSqlDatabase);
	}
}
