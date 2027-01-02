/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import javax.sql.DataSource;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;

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
	private final Supplier<Clock> clocks;

	private DbTest(final ConnectionSource connections, final MetadataCache metadata, final Class<?> base,
			final Supplier<Clock> clocks) {
		this.connections = connections;
		this.metadata = metadata;
		this.base = base;
		this.clocks = clocks;
	}

	/**
	 * Uses a connection of its own for every call; a load is committed. With
	 * {@code sqlapp-dbtest-spring} on the classpath, a call inside a Spring transaction
	 * that manages this {@code DataSource} joins it instead and commits nothing. The
	 * metadata of the used tables is kept as long as the {@code DataSource} exists.
	 */
	public static DbTest of(final DataSource dataSource) {
		Objects.requireNonNull(dataSource, "dataSource");
		return new DbTest(ConnectionSource.of(dataSource), MetadataCache.of(dataSource), null, Clock::systemDefaultZone);
	}

	/**
	 * Borrows a connection and its current transaction. It is never committed, rolled
	 * back as a whole or closed here, except that {@link SyncCounters#ALWAYS} can
	 * commit it on some databases.
	 */
	public static DbTest of(final Connection connection) {
		Objects.requireNonNull(connection, "connection");
		return new DbTest(ConnectionSource.borrowed(connection), new MetadataCache(), null, Clock::systemDefaultZone);
	}

	/** Looks up files relative to this class first and then from the classpath root. */
	public DbTest relativeTo(final Class<?> type) {
		return new DbTest(connections, metadata, Objects.requireNonNull(type, "type"), clocks);
	}

	/**
	 * Takes {@code now} and {@code today} in the expressions of the files from this
	 * clock. Give the same clock to the code under test. Without one, the system clock
	 * is used.
	 */
	public DbTest withClock(final Clock clock) {
		Objects.requireNonNull(clock, "clock");
		return withClock(() -> clock);
	}

	/** The clock is asked for only when an expression needs it. */
	DbTest withClock(final Supplier<Clock> clocks) {
		return new DbTest(connections, metadata, base, clocks);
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
		final List<DataSetFile> sources = DataSetFile.read(base, clocks, files);
		return run("load", names(sources), scope -> {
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
		final List<DataSetFile> sources = DataSetFile.read(base, clocks, files);
		final String differences = run("compare", names(sources), scope -> {
			final Dialect dialect = dialect(scope.connection());
			final List<TableRows> tables = TableRows.resolve(sources, metadata, scope.connection(), dialect);
			scope.flush();
			return new DataSetComparator(scope.connection(), dialect).compare(tables);
		});
		if (!differences.isEmpty()) {
			throw new AssertionError("The database does not match " + names(sources) + "\n" + differences);
		}
	}

	/**
	 * Writes all rows of tables to a data set file, as a start for a test. An existing
	 * file is replaced. The extension of the file selects the format; a CSV file holds
	 * one table and must have its name. Columns that the database computes are left out.
	 *
	 * @param file   the file, usually below {@code src/test/resources}
	 * @param tables names as in a data set file
	 * @throws DataSetException when a table does not exist, or the format cannot hold a
	 *                          value
	 */
	public void write(final Path file, final String... tables) {
		final List<String> names = List.of(tables);
		final DataSetFormat format = DataSetWriter.format(file, names);
		run("write", file.toString(), scope -> {
			final Dialect dialect = dialect(scope.connection());
			final Map<String, Table> resolved = metadata.resolve(scope.connection(), dialect, names);
			if (Set.copyOf(resolved.values().stream().map(TableRows::displayName).toList()).size() < names.size()) {
				throw new DataSetException("A table is given twice: " + String.join(", ", names));
			}
			scope.flush();
			new DataSetWriter(scope.connection(), dialect).write(file, format, resolved);
			return null;
		});
	}

	/** Forgets the metadata of this {@code DataSource}. Call it after changing tables. */
	public void clearMetadata() {
		metadata.clear();
	}

	private interface Work<T> {
		T run(ConnectionSource.Scope scope) throws SQLException;
	}

	private static String names(final List<DataSetFile> sources) {
		return String.join(", ", sources.stream().map(DataSetFile::name).toList());
	}

	private <T> T run(final String action, final String files, final Work<T> work) {
		try (ConnectionSource.Scope scope = connections.open()) {
			return work.run(scope);
		} catch (final SQLException e) {
			throw new DbTestException("Cannot " + action + " " + files + ": " + e.getMessage(), e);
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
