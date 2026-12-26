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
	private static final Pattern VERSION = Pattern.compile("-TiDB-v(\\d+)\\.(\\d+)", Pattern.CASE_INSENSITIVE);
	private static final Dialect TIDB75 = new TiDb75();
	private static final Dialect TIDB76 = new TiDb76();

	/** Creates the resolver for TiDB 7.5 LTS and later 7.x and 8.x releases. */
	public TiDbDialectResolver() {
		super("TiDB", (major, minor, revision) -> release(major, minor));
	}

	private static Dialect release(final int major, final int minor) {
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
		if (options == null) {
			return dialect;
		}
		final var mysqlOptions = new java.util.LinkedHashMap<>(options);
		mysqlOptions.remove("tidb.maintenanceClusterId");
		mysqlOptions.remove("tidb.readExtendedTableOptions");
		final var mapping = MySqlTinyInt1Mapping.fromOptions(mysqlOptions);
		if (options.containsKey("tidb.maintenanceClusterId") || options.containsKey("tidb.readExtendedTableOptions")) {
			if (!(dialect instanceof TiDb75 tidb)) {
				throw new IllegalArgumentException("Not a TiDB dialect: " + dialect);
			}
			final String id = options.getOrDefault("tidb.maintenanceClusterId", tidb.getMaintenanceClusterId());
			if (options.containsKey("tidb.maintenanceClusterId") && (id == null || id.isBlank())) {
				throw new IllegalArgumentException("tidb.maintenanceClusterId must not be blank");
			}
			String extended = options.get("tidb.readExtendedTableOptions");
			if (options.containsKey("tidb.readExtendedTableOptions")
					&& !"true".equalsIgnoreCase(extended) && !"false".equalsIgnoreCase(extended)) {
				throw new IllegalArgumentException("tidb.readExtendedTableOptions must be true or false");
			}
			boolean read = extended == null ? tidb.isReadExtendedTableOptions() : Boolean.parseBoolean(extended);
			var effective = mapping == null ? tidb.getTinyInt1Mapping() : mapping;
			return dialect instanceof TiDb76 ? new TiDb76(effective, id, read) : new TiDb75(effective, id, read);
		}
		if (mapping == null) {
			return dialect;
		}
		if (dialect instanceof TiDb76 tidb) {
			return new TiDb76(mapping, tidb.getMaintenanceClusterId(), tidb.isReadExtendedTableOptions());
		}
		if (dialect instanceof TiDb75 tidb) {
			return new TiDb75(mapping, tidb.getMaintenanceClusterId(), tidb.isReadExtendedTableOptions());
		}
		throw new IllegalArgumentException("Not a TiDB dialect: " + dialect);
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
					return release(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
				} catch (final IllegalArgumentException e) {
					throw new IllegalStateException("Unsupported TiDB server release: " + version, e);
				}
			}
			if (explicit) {
				return release(metadata.getDatabaseMajorVersion(), metadata.getDatabaseMinorVersion());
			}
			return null;
		} catch (final SQLException e) {
			throw new IllegalStateException("Failed to identify TiDB from JDBC metadata", e);
		}
	}
}
