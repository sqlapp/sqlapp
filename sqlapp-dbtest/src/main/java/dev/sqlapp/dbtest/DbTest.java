/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

import javax.sql.DataSource;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;

/**
 * Loads test data from files and compares tables with files.
 *
 * <pre>
 * DbTest db = DbTest.of(dataSource);
 * db.load("users.yml");
 * service.rename(1, "Sato");
 * db.assertMatches("users-expected.yml");
 * </pre>
 *
 * Loading works only with embedded databases, loopback addresses and hosts that
 * are allowed with {@value AllowedHosts#PROPERTY}. Data set files can contain
 * expressions and are trusted like test source code.
 */
public final class DbTest {

	private final ConnectionSource connections;
	private final MetadataCache metadata;
	private final Class<?> base;

	private DbTest(final ConnectionSource connections, final MetadataCache metadata, final Class<?> base) {
		this.connections = connections;
		this.metadata = metadata;
		this.base = base;
	}

	/**
	 * Uses a connection of its own for every call; a load is committed. With
	 * {@code sqlapp-dbtest-spring} on the classpath, a call inside a Spring transaction
	 * that manages this {@code DataSource} joins it instead and commits nothing. The
	 * metadata of the used tables is kept as long as the {@code DataSource} exists.
	 */
	public static DbTest of(final DataSource dataSource) {
		Objects.requireNonNull(dataSource, "dataSource");
		return new DbTest(ConnectionSource.of(dataSource), MetadataCache.of(dataSource), null);
	}

	/**
	 * Borrows a connection and its current transaction. It is never committed, rolled
	 * back as a whole or closed here, except that {@link SyncCounters#ALWAYS} can
	 * commit it on some databases.
	 */
	public static DbTest of(final Connection connection) {
		Objects.requireNonNull(connection, "connection");
		return new DbTest(ConnectionSource.borrowed(connection), new MetadataCache(), null);
	}

	/** Looks up files relative to this class first and then from the classpath root. */
	public DbTest relativeTo(final Class<?> type) {
		return new DbTest(connections, metadata, Objects.requireNonNull(type, "type"));
	}

	/** Loads files with {@link LoadOptions#defaults()}. */
	public LoadResult load(final String... files) {
		return load(LoadOptions.defaults(), files);
	}

	/**
	 * Loads files. They are merged before anything runs. When loading fails, no change
	 * remains.
	 *
	 * @throws DataSetException when a file does not fit the database
	 * @throws DbTestException  when the host is not allowed or the database refuses a
	 *                          statement
	 */
	public LoadResult load(final LoadOptions options, final String... files) {
		Objects.requireNonNull(options, "options");
		final List<DataSetFile> sources = DataSetFile.read(base, files);
		return run("load", sources, scope -> {
			AllowedHosts.check(scope.connection().getMetaData().getURL());
			final Dialect dialect = dialect(scope.connection());
			final List<TableRows> tables = TableRows.resolve(sources, metadata, scope.connection(), dialect);
			final LoadResult result = new DataSetLoader(scope, dialect, options, metadata).load(tables);
			scope.clear();
			return result;
		});
	}

	/**
	 * Compares the tables in the files with the database.
	 *
	 * @throws AssertionError   when rows differ; the message lists all differences
	 * @throws DataSetException when a file does not fit the database
	 */
	public void assertMatches(final String... files) {
		final List<DataSetFile> sources = DataSetFile.read(base, files);
		final String differences = run("compare", sources, scope -> {
			final Dialect dialect = dialect(scope.connection());
			final List<TableRows> tables = TableRows.resolve(sources, metadata, scope.connection(), dialect);
			scope.flush();
			return new DataSetComparator(scope.connection(), dialect).compare(tables);
		});
		if (!differences.isEmpty()) {
			throw new AssertionError("The database does not match "
					+ String.join(", ", sources.stream().map(DataSetFile::name).toList()) + "\n" + differences);
		}
	}

	/** Forgets the metadata of this {@code DataSource}. Call it after changing tables. */
	public void clearMetadata() {
		metadata.clear();
	}

	private interface Work<T> {
		T run(ConnectionSource.Scope scope) throws SQLException;
	}

	private <T> T run(final String action, final List<DataSetFile> sources, final Work<T> work) {
		try (ConnectionSource.Scope scope = connections.open()) {
			return work.run(scope);
		} catch (final SQLException e) {
			throw new DbTestException("Cannot " + action + " "
					+ String.join(", ", sources.stream().map(DataSetFile::name).toList()) + ": " + e.getMessage(), e);
		}
	}

	/** The general dialect would work in part and report wrong differences, so it is refused. */
	private static Dialect dialect(final Connection connection) throws SQLException {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		if (dialect.getClass() == Dialect.class) {
			throw new DbTestException("No sqlapp dialect for " + connection.getMetaData().getDatabaseProductName()
					+ " on the test classpath. Add the module of the database, such as sqlapp-core-h2 or"
					+ " sqlapp-core-postgres");
		}
		return dialect;
	}
}
