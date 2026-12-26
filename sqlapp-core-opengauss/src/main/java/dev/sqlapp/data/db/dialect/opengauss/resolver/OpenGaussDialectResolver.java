/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.resolver;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussA;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver;

/**
 * Resolves openGauss. The server reports PostgreSQL 9.2.4 to every JDBC
 * driver, including the openGauss driver, so a connection is identified by
 * the {@code version()} banner. Only connections that report a 9.2 server run
 * that query; newer PostgreSQL servers are left to the other resolvers without
 * an extra round trip. An openGauss connection then reads
 * {@code sql_compatibility}: {@code PG} resolves to {@link OpenGauss},
 * {@code A} to {@link OpenGaussA}, and any other mode is rejected.
 * <p>
 * Explicit resolution takes the <strong>openGauss release</strong>, for
 * example {@code getDialect("openGauss", 7, 0, null)}, not the reported
 * PostgreSQL version. Without the {@value OpenGaussSqlCompatibility#OPTION_NAME}
 * dialect option it resolves a {@code PG} database; Schema XML read from
 * openGauss records the option.
 */
public class OpenGaussDialectResolver extends ProductNameDialectResolver {
	/** The first openGauss release this dialect supports. */
	public static final int MINIMUM_MAJOR_VERSION = 5;

	private static final Pattern BANNER = Pattern.compile(
			"^\\s*\\(openGauss(?:-lite)?\\s+([0-9]+)\\.([0-9]+)(?:\\.([0-9]+))?\\b.*",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private static final Map<String, OpenGauss> DIALECTS = new ConcurrentHashMap<>();

	/** Creates the service-loaded resolver. */
	public OpenGaussDialectResolver() {
		super("openGauss(?:-lite)?",
				(major, minor, revision) -> dialect(major, minor, revision, OpenGaussSqlCompatibility.PG));
	}

	/**
	 * The dialect of one openGauss release and database mode.
	 *
	 * @param major         openGauss major release
	 * @param minor         openGauss minor release
	 * @param revision      openGauss revision, or null
	 * @param compatibility database mode
	 * @return the shared dialect instance
	 * @throws IllegalArgumentException before openGauss 5.0
	 */
	public static OpenGauss dialect(final int major, final int minor, final Integer revision,
			final OpenGaussSqlCompatibility compatibility) {
		if (major < MINIMUM_MAJOR_VERSION) {
			throw new IllegalArgumentException("Unsupported openGauss release: " + major + ". Expected "
					+ MINIMUM_MAJOR_VERSION + ".0 or later; supply the openGauss release, not the PostgreSQL "
					+ "version 9.2 that the server reports.");
		}
		return DIALECTS.computeIfAbsent(major + "." + minor + "." + revision + "." + compatibility,
				key -> switch (compatibility) {
				case A -> new OpenGaussA(major, minor, revision);
				case B -> new OpenGaussB(major, minor, revision);
				default -> new OpenGauss(major, minor, revision, compatibility);
				});
	}

	/** Runs before the EDB, Aurora and AlloyDB probes, which query the server too. */
	@Override
	protected int order() {
		return -50;
	}

	@Override
	public Dialect resolveDatabaseMetaData(final DatabaseMetaData metadata) {
		return resolveDatabaseMetaData(metadata, Map.of());
	}

	/**
	 * Identifies openGauss and its database mode. A
	 * {@value OpenGaussSqlCompatibility#OPTION_NAME} option must match the mode
	 * of the connected database.
	 */
	@Override
	public Dialect resolveDatabaseMetaData(final DatabaseMetaData metadata, final Map<String, String> dialectOptions) {
		try {
			final String name = metadata.getDatabaseProductName();
			// A driver naming the product still reports the PostgreSQL version, so
			// the release always comes from the banner.
			final boolean named = match(name);
			if (!named) {
				if (!"PostgreSQL".equalsIgnoreCase(name)) {
					return null;
				}
				final String version = metadata.getDatabaseProductVersion();
				if (version == null || !version.startsWith("9.2")) {
					return null;
				}
			}
			final var connection = metadata.getConnection();
			if (connection == null) {
				throw new IllegalStateException("openGauss identification requires a JDBC connection; "
						+ "use an explicit product name for offline resolution.");
			}
			// version() exists on PostgreSQL 9.2 too, so this query cannot fail there
			// and abort a caller-owned transaction.
			final String banner = single(connection, "SELECT pg_catalog.version()");
			final Matcher release = banner == null ? null : BANNER.matcher(banner);
			if (release == null || !release.matches()) {
				if (named) {
					throw new IllegalStateException(
							"Cannot read the openGauss release from the version() banner: " + banner);
				}
				return null;
			}
			final OpenGaussSqlCompatibility requested = compatibility(dialectOptions);
			// Only openGauss has this parameter, so it is read after the banner matched.
			final OpenGaussSqlCompatibility actual;
			try {
				actual = OpenGaussSqlCompatibility.parse(single(connection, "SHOW sql_compatibility"));
			} catch (final IllegalArgumentException e) {
				throw new IllegalStateException(e.getMessage(), e);
			}
			if (actual == OpenGaussSqlCompatibility.B && Integer.parseInt(single(connection,
					"SELECT count(*) FROM pg_catalog.pg_extension WHERE extname = 'dolphin'")) == 0) {
				throw new IllegalStateException("The openGauss B database has no dolphin extension. sqlapp reads"
						+ " and writes B databases with the MySQL syntax of dolphin, which openGauss installs"
						+ " in a new B database when the server includes it.");
			}
			if (requested != null && requested != actual) {
				throw new IllegalStateException("Dialect option " + OpenGaussSqlCompatibility.OPTION_NAME + "="
						+ requested + " does not match the connected openGauss database, whose sql_compatibility is "
						+ actual);
			}
			return dialect(Integer.parseInt(release.group(1)), Integer.parseInt(release.group(2)),
					release.group(3) == null ? null : Integer.valueOf(release.group(3)), actual);
		} catch (final SQLException e) {
			throw new IllegalStateException("Failed to identify openGauss from JDBC metadata", e);
		}
	}

	private static String single(final java.sql.Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			if (!rows.next()) {
				throw new IllegalStateException(sql + " returned no row");
			}
			return rows.getString(1);
		}
	}

	/**
	 * Applies {@value OpenGaussSqlCompatibility#OPTION_NAME} ({@code PG},
	 * {@code A} or {@code C}) to an openGauss dialect of the same release.
	 */
	@Override
	public Dialect applyDialectOptions(final Dialect dialect, final Map<String, String> dialectOptions) {
		final OpenGaussSqlCompatibility compatibility = compatibility(dialectOptions);
		if (compatibility == null) {
			return dialect;
		}
		if (!(dialect instanceof OpenGauss openGauss)) {
			throw new IllegalArgumentException("Not an openGauss dialect: " + dialect);
		}
		return dialect(openGauss.getReleaseMajor(), openGauss.getReleaseMinor(), openGauss.getReleaseRevision(),
				compatibility);
	}

	private static OpenGaussSqlCompatibility compatibility(final Map<String, String> dialectOptions) {
		if (dialectOptions == null || dialectOptions.isEmpty()) {
			return null;
		}
		OpenGaussSqlCompatibility result = null;
		for (final Map.Entry<String, String> entry : dialectOptions.entrySet()) {
			if (!OpenGaussSqlCompatibility.OPTION_NAME.equalsIgnoreCase(entry.getKey())) {
				throw new IllegalArgumentException("Unsupported dialect option for openGauss: " + entry.getKey()
						+ ". Supported options: " + OpenGaussSqlCompatibility.OPTION_NAME);
			}
			result = OpenGaussSqlCompatibility.parse(entry.getValue());
		}
		return result;
	}

	/**
	 * Reads the openGauss release from a {@code version()} banner such as
	 * {@code (openGauss 7.0.0-RC3 build 01b7e318) compiled at ...}.
	 *
	 * @param banner the banner
	 * @return the release major version, or null when the banner is not openGauss
	 */
	public static Integer releaseMajor(final String banner) {
		if (banner == null) {
			return null;
		}
		final Matcher matcher = BANNER.matcher(banner);
		return matcher.matches() ? Integer.valueOf(matcher.group(1)) : null;
	}
}
