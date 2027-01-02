/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.resolver;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.DialectHolder;
import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import dev.sqlapp.data.db.dialect.resolver.VersionResolver;

/**
 * Resolves Google BigQuery JDBC connections to the BigQuery dialect.
 */
public class BigQueryDialectResolver extends ProductNameDialectResolver {

	public BigQueryDialectResolver() {
		super(".*BigQuery.*", new BigQueryVersionResolver());
	}

	@Override
	public Dialect resolveDatabaseMetaData(final DatabaseMetaData metadata) {
		Dialect dialect = super.resolveDatabaseMetaData(metadata);
		if (dialect != null) {
			return dialect;
		}
		try {
			final String url = metadata.getURL();
			if (url != null && url.regionMatches(true, 0, "jdbc:bigquery:", 0, 14)) {
				return DialectHolder.defaultDialect;
			}
			final String driver = metadata.getDriverName();
			if (driver != null && driver.toLowerCase(java.util.Locale.ROOT).contains("bigquery")) {
				return DialectHolder.defaultDialect;
			}
		} catch (SQLException e) {
			// Fall through to null when metadata cannot be inspected.
		}
		return null;
	}

	static class BigQueryVersionResolver implements VersionResolver {

		private static final long serialVersionUID = 1L;

		@Override
		public Dialect getDialect(final int majorVersion, final int minorVersion, final Integer revision) {
			return DialectHolder.defaultDialect;
		}
	}
}
