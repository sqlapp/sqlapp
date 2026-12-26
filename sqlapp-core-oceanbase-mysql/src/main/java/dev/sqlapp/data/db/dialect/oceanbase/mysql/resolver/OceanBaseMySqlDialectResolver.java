/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.resolver;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;

/**
 * Resolves OceanBase MySQL-mode tenants by OceanBase release, not by the MySQL
 * version the server reports.
 * <p>
 * MySQL Connector/J reports product {@code MySQL} and only the MySQL-compatible
 * version ({@code 5.7.25}). When the driver does not expose the full server
 * version ({@code 5.7.25-OceanBase_CE-v4.3.5.6}), one read-only
 * {@code SHOW VARIABLES} query reads {@code version_comment}. Non-OceanBase
 * MySQL servers fall back to the MySQL resolver; identification does not
 * change transaction state or the MySQL product-name cache.
 * <p>
 * OceanBase Connector/J reports product {@code OceanBase} and the OceanBase
 * release as the version ({@code 4.3.5.6}) in both MySQL and Oracle mode, so
 * one read-only {@code SHOW VARIABLES} query reads
 * {@code ob_compatibility_mode}; Oracle-mode tenants are not resolved here.
 * With {@code useCompatibleMetadata=true} the driver reports {@code MySQL} and
 * the {@code version_comment} path applies.
 */
public class OceanBaseMySqlDialectResolver extends ProductNameDialectResolver {
	/** Full server version, for example {@code 5.7.25-OceanBase_CE-v4.3.5.6}. */
	private static final Pattern VERSION = Pattern.compile("-OceanBase(?:_CE)?-v(\\d+)\\.(\\d+)",
			Pattern.CASE_INSENSITIVE);
	/** {@code version_comment}, for example {@code OceanBase_CE 4.3.5.6 (r1...)}. */
	private static final Pattern COMMENT = Pattern.compile("^OceanBase(?:_CE)?\\s+v?(\\d+)\\.(\\d+)",
			Pattern.CASE_INSENSITIVE);
	/** Release reported by OceanBase Connector/J, for example {@code 4.3.5.6}. */
	private static final Pattern DRIVER_RELEASE = Pattern.compile("^v?(\\d+)\\.(\\d+)");
	private static final Dialect OCEANBASE42 = new OceanBaseMySql42();
	private static final Dialect OCEANBASE42_NUMERIC = new OceanBaseMySql42(MySqlTinyInt1Mapping.NUMERIC);
	private static final Dialect OCEANBASE43 = new OceanBaseMySql43();
	private static final Dialect OCEANBASE43_NUMERIC = new OceanBaseMySql43(MySqlTinyInt1Mapping.NUMERIC);

	/** Creates the resolver for OceanBase 4.2 and later 4.x MySQL-mode tenants. */
	public OceanBaseMySqlDialectResolver() {
		super("OceanBase[ _-]?MySQL", (major, minor, revision) -> release(major, minor));
	}

	private static Dialect release(final int major, final int minor) {
		if (major == 4 && minor == 2) {
			return OCEANBASE42;
		}
		if (major == 4 && minor >= 3) {
			return OCEANBASE43;
		}
		throw new IllegalArgumentException("Unsupported OceanBase release: " + major + "." + minor
				+ ". Expected OceanBase 4.2 or a later 4.x release; supply the OceanBase release, "
				+ "not the MySQL version the server reports.");
	}

	@Override
	public Dialect applyDialectOptions(final Dialect dialect, final Map<String, String> options) {
		final var mapping = MySqlTinyInt1Mapping.fromOptions(options);
		if (mapping == null)
			return dialect;
		final boolean numeric = mapping == MySqlTinyInt1Mapping.NUMERIC;
		if (dialect instanceof OceanBaseMySql43)
			return numeric ? OCEANBASE43_NUMERIC : OCEANBASE43;
		if (dialect instanceof OceanBaseMySql42)
			return numeric ? OCEANBASE42_NUMERIC : OCEANBASE42;
		throw new IllegalArgumentException("Not an OceanBase MySQL dialect: " + dialect);
	}

	@Override
	protected int order() {
		// Before Aurora MySQL, which queries every MySQL connection.
		return -30;
	}

	@Override
	public Dialect resolveDatabaseMetaData(final DatabaseMetaData metadata) {
		try {
			final String product = metadata.getDatabaseProductName();
			if ("OceanBase".equalsIgnoreCase(product)) {
				return resolveVendorDriver(metadata);
			}
			final boolean explicit = match(product);
			if (!explicit && !"MySQL".equalsIgnoreCase(product)) {
				return null;
			}
			final String version = metadata.getDatabaseProductVersion();
			final Matcher matcher = version == null ? null : VERSION.matcher(version);
			if (matcher != null && matcher.find()) {
				return release(matcher, version);
			}
			if (explicit) {
				return release(metadata.getDatabaseMajorVersion(), metadata.getDatabaseMinorVersion());
			}
			final String comment = variable(metadata, "version_comment");
			if (comment == null || !comment.regionMatches(true, 0, "OceanBase", 0, "OceanBase".length())) {
				return null;
			}
			final Matcher release = COMMENT.matcher(comment);
			if (!release.find()) {
				throw new IllegalStateException("Unrecognized OceanBase release: " + comment);
			}
			return release(release, comment);
		} catch (final SQLException e) {
			throw new IllegalStateException("Failed to identify OceanBase from JDBC metadata", e);
		}
	}

	/** OceanBase Connector/J: the tenant mode decides, the version is the release. */
	private Dialect resolveVendorDriver(final DatabaseMetaData metadata) throws SQLException {
		final String mode;
		try {
			mode = variable(metadata, "ob_compatibility_mode");
		} catch (final SQLException e) {
			// OceanBase Oracle-mode tenants reject MySQL SHOW VARIABLES with ORA-00900.
			if (isOracleModeSyntaxError(e)) {
				return null;
			}
			throw e;
		}
		if (!"MYSQL".equalsIgnoreCase(mode)) {
			return null;
		}
		final String version = metadata.getDatabaseProductVersion();
		final Matcher matcher = version == null ? null : DRIVER_RELEASE.matcher(version);
		if (matcher == null || !matcher.find()) {
			throw new IllegalStateException("Unrecognized OceanBase release: " + version);
		}
		return release(matcher, version);
	}

	private static boolean isOracleModeSyntaxError(final SQLException e) {
		return e.getErrorCode() == 900 || (e.getMessage() != null && e.getMessage().contains("ORA-00900"));
	}

	/** @return the value of one session variable, or {@code null} without a row */
	private static String variable(final DatabaseMetaData metadata, final String name) throws SQLException {
		final var connection = metadata.getConnection();
		if (connection == null) {
			throw new IllegalStateException(
					"OceanBase identification requires a JDBC connection; use an explicit OceanBase MySQL name offline.");
		}
		// WHERE uses exact equality: '_' in a LIKE pattern would be a wildcard.
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SHOW VARIABLES WHERE Variable_name = '" + name + "'")) {
			return rows.next() ? rows.getString(2) : null;
		}
	}

	private static Dialect release(final Matcher matcher, final String source) {
		try {
			return release(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
		} catch (final IllegalArgumentException e) {
			throw new IllegalStateException("Unsupported OceanBase server release: " + source, e);
		}
	}
}
