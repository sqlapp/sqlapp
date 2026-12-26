/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.resolver;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.regex.Pattern;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;
import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresUtils;

/**
 * Recognizes the Cockroach release banner independently of PostgreSQL
 * server_version. With the PostgreSQL JDBC driver the banner comes from the
 * {@value #CRDB_VERSION} parameter the server reports at session start, so an
 * ordinary PostgreSQL connection is not queried.
 */
public class CockroachDialectResolver extends ProductNameDialectResolver {
	private static final java.util.Map<String, Dialect> DIALECTS = new java.util.concurrent.ConcurrentHashMap<>();
	/** The session parameter in which CockroachDB reports its release banner. */
	public static final String CRDB_VERSION = "crdb_version";
	private static final Pattern VERSION = Pattern.compile("^CockroachDB.*?v([0-9]+)\\.([0-9]+)\\..*",
			Pattern.CASE_INSENSITIVE);

	public CockroachDialectResolver() {
		super("Cockroach(?:DB)?", (major, minor, revision) -> resolve(major, minor));
	}

	private static Dialect resolve(int major, int minor) {
		if (major < 24 || major == 24 && minor < 3)
			throw new IllegalArgumentException("CockroachDB dialect requires release 24.3 or later");
		// Every supported release uses the 24.3 behavior; the release is kept so a
		// Schema model records it.
		return DIALECTS.computeIfAbsent(major + "." + minor, key -> new CockroachDB(major, minor));
	}

	@Override
	public Dialect resolveDatabaseMetaData(DatabaseMetaData metadata) {
		try {
			String product = metadata.getDatabaseProductName();
			if (!"PostgreSQL".equalsIgnoreCase(product) && !match(product))
				return null;
			String version = metadata.getDatabaseProductVersion();
			var matcher = VERSION.matcher(version == null ? "" : version);
			if (matcher.matches())
				return resolve(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
			// The PostgreSQL JDBC driver exposes only server_version (13.0.0) here.
			// CockroachDB also reports its release banner as the crdb_version
			// parameter when the session starts, so reading it costs no query, and a
			// PostgreSQL server that does not report it is not CockroachDB.
			var connection = metadata.getConnection();
			var reported = connection == null ? null
					: PostgresUtils.getReportedParameter(connection, CRDB_VERSION);
			if (reported != null) {
				if (reported.isPresent()) {
					matcher = VERSION.matcher(reported.get());
					if (matcher.matches())
						return resolve(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
					throw new IllegalArgumentException("Cannot identify CockroachDB release: " + reported.get());
				}
			} else if (connection != null) {
				// Another driver: version() is authoritative.
				try (var sql = connection.createStatement();
						var rows = sql.executeQuery("SELECT version()")) {
					if (rows.next()) {
						matcher = VERSION.matcher(rows.getString(1));
						if (matcher.matches())
							return resolve(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
					}
				}
			}
			if (match(product))
				throw new IllegalArgumentException("Cannot identify CockroachDB release: " + version);
			return null;
		} catch (SQLException e) {
			throw new IllegalStateException("Failed to identify CockroachDB", e);
		}
	}
}
