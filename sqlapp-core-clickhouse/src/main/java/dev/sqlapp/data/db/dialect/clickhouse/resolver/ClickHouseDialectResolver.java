/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.resolver;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.regex.Pattern;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;

/** Resolves ClickHouse server versions, not JDBC driver versions. */
public class ClickHouseDialectResolver extends ProductNameDialectResolver {
	private static final Pattern VERSION = Pattern.compile("v?(\\d+)\\.(\\d+)(?:\\..*)?");

	public ClickHouseDialectResolver() {
		super("(?i:ClickHouse)", (major, minor, revision) -> {
			if (major < 24 || major == 24 && minor < 8)
				throw new UnsupportedOperationException(
						"ClickHouse 24.8 or later is required; found " + major + "." + minor);
			return major > 24 || minor >= 10 ? DialectHolder.clickhouse2410 : DialectHolder.clickhouse248;
		});
	}

	@Override
	public Dialect resolveDatabaseMetaData(final DatabaseMetaData metadata) {
		try {
			if (!"ClickHouse".equalsIgnoreCase(metadata.getDatabaseProductName()))
				return null;
			String version = metadata.getDatabaseProductVersion();
			var matcher = VERSION.matcher(version == null ? "" : version.trim());
			if (!matcher.matches())
				throw new IllegalArgumentException("Unrecognized ClickHouse server version: " + version);
			return getDialect(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)), null);
		} catch (SQLException e) {
			throw new IllegalStateException("Failed to read ClickHouse product metadata", e);
		}
	}
}
