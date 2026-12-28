/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.resolver;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.dialect.tidb.TiDb76;
import dev.sqlapp.data.db.dialect.tidb.TiDb856;

/**
 * Resolves TiDB by its own release, not by the MySQL version it reports.
 * <p>
 * MySQL Connector/J reports product {@code MySQL} and the full server version,
 * for example {@code 8.0.11-TiDB-v8.5.4}, so identification needs no query.
 * Other MySQL servers fall back to the other resolvers, and identification does
 * not change transaction state or the MySQL product-name cache.
 */
public class TiDbDialectResolver extends ProductNameDialectResolver {
	/** Full server version, for example {@code 8.0.11-TiDB-v8.5.4}. */
	private static final Pattern VERSION = Pattern.compile("-TiDB-v(\\d+)\\.(\\d+)(?:\\.(\\d+))?", Pattern.CASE_INSENSITIVE);
	private static final Dialect TIDB75 = new TiDb75();
	private static final Dialect TIDB76 = new TiDb76();
	private static final Dialect TIDB856 = new TiDb856();

	/** Creates the resolver for TiDB 7.5 LTS and later 7.x and 8.x releases. */
	public TiDbDialectResolver() {
		super("TiDB", (major, minor, revision) -> release(major, minor, revision));
	}

	private static Dialect release(final int major, final int minor, final Integer revision) {
		if (major == 8 && (minor > 5 || minor == 5 && revision != null && revision >= 6)) {
			return TIDB856;
		}
		if (major == 7 && minor == 5) {
			return TIDB75;
		}
		if (major == 7 && minor > 5 || major == 8) {
			return TIDB76;
		}
		throw new IllegalArgumentException("Unsupported TiDB release: " + major + "." + minor
				+ ". Expected TiDB 7.5 or a later 7.x or 8.x release; supply the TiDB release, "
				+ "not the MySQL version the server reports.");
	}

	@Override
	public Dialect applyDialectOptions(final Dialect dialect, final Map<String, String> options) {
		if (options == null) return dialect;
		if (!(dialect instanceof TiDb75 tidb)) throw new IllegalArgumentException("Not a TiDB dialect: " + dialect);
		final var mysqlOptions = new java.util.LinkedHashMap<>(options);
		for (String name : java.util.List.of("tidb.maintenanceClusterId", "tidb.readExtendedTableOptions", "tidb.assumeWritesStopped"))
			mysqlOptions.remove(name);
		final var mapping = MySqlTinyInt1Mapping.fromOptions(mysqlOptions);
		final String id = options.getOrDefault("tidb.maintenanceClusterId", tidb.getMaintenanceClusterId());
		if (options.containsKey("tidb.maintenanceClusterId") && (id == null || id.isBlank()))
			throw new IllegalArgumentException("tidb.maintenanceClusterId must not be blank");
		boolean read = booleanOption(options, "tidb.readExtendedTableOptions", tidb.isReadExtendedTableOptions());
		boolean stopped = booleanOption(options, "tidb.assumeWritesStopped", tidb.isAssumeWritesStopped());
		var effective = mapping == null ? tidb.getTinyInt1Mapping() : mapping;
		return dialect instanceof TiDb856 ? new TiDb856(effective, id, read, stopped)
				: dialect instanceof TiDb76 ? new TiDb76(effective, id, read, stopped) : new TiDb75(effective, id, read, stopped);
	}

	private static boolean booleanOption(Map<String, String> options, String name, boolean fallback) {
		if (!options.containsKey(name)) return fallback;
		String value = options.get(name);
		if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value))
			throw new IllegalArgumentException(name + " must be true or false");
		return Boolean.parseBoolean(value);
	}

	@Override
	protected int order() {
		// Before OceanBase and Aurora MySQL, which query MySQL connections; TiDB needs
		// no query.
		return -40;
	}

	@Override
	public Dialect resolveDatabaseMetaData(final DatabaseMetaData metadata) {
		try {
			final String product = metadata.getDatabaseProductName();
			final boolean explicit = match(product);
			if (!explicit && !"MySQL".equalsIgnoreCase(product)) {
				return null;
			}
			final String version = metadata.getDatabaseProductVersion();
			final Matcher matcher = version == null ? null : VERSION.matcher(version);
			if (matcher != null && matcher.find()) {
				try {
					return release(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
							matcher.group(3) == null ? null : Integer.valueOf(matcher.group(3)));
				} catch (final IllegalArgumentException e) {
					throw new IllegalStateException("Unsupported TiDB server release: " + version, e);
				}
			}
			if (explicit) {
				return release(metadata.getDatabaseMajorVersion(), metadata.getDatabaseMinorVersion(), null);
			}
			return null;
		} catch (final SQLException e) {
			throw new IllegalStateException("Failed to identify TiDB from JDBC metadata", e);
		}
	}
}
