/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlTableOptions.*;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Table;

/**
 * OceanBase table storage options: reading, recreation and ALTER on the shared
 * disposable OceanBase CE observer, in databases owned by this class.
 */
class OceanBaseMySqlTableOptionsTest {
	private static final String TABLEGROUP_NAME = "sqlapp_tg_" + Long.toHexString(System.nanoTime());
	private static String source;
	private static String target;

	@BeforeAll
	static void start() throws SQLException {
		source = OceanBaseTestServer.createDatabase("sqlapp_obo_");
		target = OceanBaseTestServer.createDatabase("sqlapp_obo_");
		try (var connection = OceanBaseTestServer.connect(source, null)) {
			execute(connection, "CREATE TABLEGROUP " + TABLEGROUP_NAME);
		}
	}

	@AfterAll
	static void stop() throws SQLException {
		OceanBaseTestServer.dropDatabase(source);
		OceanBaseTestServer.dropDatabase(target);
		try (var connection = OceanBaseTestServer.connect("", null)) {
			execute(connection, "DROP TABLEGROUP IF EXISTS " + TABLEGROUP_NAME);
		}
	}

	private static void execute(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static Dialect dialect(final Connection connection) {
		return assertInstanceOf(OceanBaseMySql42.class, DialectResolver.getInstance().getDialect(connection));
	}

	private static List<Table> read(final Connection connection, final Dialect dialect, final String database,
			final String name) {
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName(database);
		reader.setObjectName(name);
		return reader.getAllFull(connection);
	}

	private static Table readOne(final Connection connection, final Dialect dialect, final String database,
			final String name) {
		var tables = read(connection, dialect, database, name);
		assertEquals(1, tables.size(), tables.toString());
		return tables.getFirst();
	}

	private static Map<String, String> options(final Table table) {
		var options = new TreeMap<String, String>();
		table.getSpecifics().forEach((key, value) -> {
			if (key.startsWith("OB_"))
				options.put(key, value);
		});
		return options;
	}

	private static void run(final Connection connection, final Dialect dialect, final List<String> sql)
			throws SQLException {
		for (var text : sql)
			execute(connection, text);
	}

	private static List<String> create(final Dialect dialect, final Table table) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry.createSql(table, SqlType.CREATE).stream().map(o -> o.getSqlText()).toList();
	}

	private static List<String> alter(final Dialect dialect, final Table original, final Table changed) {
		var difference = original.diff(changed, new DefaultSchemaEqualsHandler());
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry.getSqlFactory(difference).createDiffSql(difference).stream().map(o -> o.getSqlText())
				.toList();
	}

	@Test
	void readsOptionsWithConstantQueriesAndRecreatesThem() throws Exception {
		boolean release43 = OceanBaseTestServer.release43();
		try (var connection = OceanBaseTestServer.connect(source, null)) {
			var dialect = dialect(connection);
			var expected = new TreeMap<String, Map<String, String>>();
			execute(connection, "CREATE TABLE o_plain(id INT PRIMARY KEY)");
			expected.put("o_plain", Map.of());
			execute(connection, "CREATE TABLE o_opts(id INT PRIMARY KEY, v VARCHAR(10)) COMPRESSION='lz4_1.0'"
					+ " BLOCK_SIZE=32768 TABLEGROUP=" + TABLEGROUP_NAME + " TABLE_MODE='queuing'");
			expected.put("o_opts", Map.of(COMPRESSION, "lz4_1.0", BLOCK_SIZE, "32768", TABLEGROUP, TABLEGROUP_NAME,
					TABLE_MODE, "QUEUING"));
			execute(connection, "CREATE TABLE o_dup(id INT PRIMARY KEY) DUPLICATE_SCOPE='cluster' TABLE_MODE='extreme'");
			expected.put("o_dup", Map.of(DUPLICATE_SCOPE, "CLUSTER", TABLE_MODE, "EXTREME"));
			execute(connection, "CREATE TABLE o_part(id INT PRIMARY KEY, v INT) COMPRESSION='lz4_1.0'"
					+ " PARTITION BY HASH(id) PARTITIONS 4" + (release43 ? " WITH COLUMN GROUP(each column)" : ""));
			expected.put("o_part", release43 ? Map.of(COMPRESSION, "lz4_1.0", COLUMN_GROUP, "each column")
					: Map.of(COMPRESSION, "lz4_1.0"));
			if (release43) {
				execute(connection, "CREATE TABLE o_cols(id INT PRIMARY KEY, a INT) WITH COLUMN GROUP(each column)");
				expected.put("o_cols", Map.of(COLUMN_GROUP, "each column"));
				execute(connection,
						"CREATE TABLE o_both(id INT PRIMARY KEY, a INT) WITH COLUMN GROUP(all columns, each column)");
				expected.put("o_both", Map.of(COLUMN_GROUP, "all columns, each column"));
				execute(connection, "CREATE TABLE o_heap(id INT PRIMARY KEY, a INT) ORGANIZATION HEAP COMPRESSION='none'"
						+ " WITH COLUMN GROUP(all columns)");
				expected.put("o_heap", Map.of(ORGANIZATION, "HEAP", COMPRESSION, "none", COLUMN_GROUP, "all columns"));
			}

			// One query for the option set, whatever the number of tables.
			var single = new AtomicInteger();
			read(CountingJdbc.wrap(connection, text -> true, single), dialect, source, "o_plain");
			var all = new AtomicInteger();
			var tables = read(CountingJdbc.wrap(connection, text -> true, all), dialect, source, null);
			assertEquals(single.get(), all.get(), "Storage options must not be read per table");

			var actual = new TreeMap<String, Map<String, String>>();
			tables.forEach(t -> actual.put(t.getName(), options(t)));
			assertEquals(expected, actual);

			for (var table : tables) {
				var copy = table.clone();
				copy.setSchemaName(target);
				run(connection, dialect, create(dialect, copy));
				assertEquals(expected.get(table.getName()),
						options(readOne(connection, dialect, target, table.getName())), table.getName());
			}
		}
	}

	@Test
	void alterAppliesChangedOptionsAndRestoresDefaults() throws Exception {
		boolean release43 = OceanBaseTestServer.release43();
		try (var connection = OceanBaseTestServer.connect(source, null)) {
			var dialect = dialect(connection);
			execute(connection, "CREATE TABLE a_opts(id INT PRIMARY KEY, a INT)");
			execute(connection, "CREATE TABLE a_dup(id INT PRIMARY KEY)");
			var plain = readOne(connection, dialect, source, "a_opts");
			assertEquals(Map.of(), options(plain));
			var changed = plain.clone();
			changed.getSpecifics().put(COMPRESSION, "lz4_1.0");
			changed.getSpecifics().put(BLOCK_SIZE, "32768");
			changed.getSpecifics().put(TABLEGROUP, TABLEGROUP_NAME);
			changed.getSpecifics().put(TABLE_MODE, "MODERATE");
			if (release43)
				changed.getSpecifics().put(COLUMN_GROUP, "each column");
			run(connection, dialect, alter(dialect, plain, changed));
			var altered = readOne(connection, dialect, source, "a_opts");
			assertEquals(options(changed), options(altered));
			if (release43) {
				var both = altered.clone();
				both.getSpecifics().put(COLUMN_GROUP, "all columns, each column");
				run(connection, dialect, alter(dialect, altered, both));
				altered = readOne(connection, dialect, source, "a_opts");
				assertEquals(options(both), options(altered));
			}
			run(connection, dialect, alter(dialect, altered, plain));
			assertEquals(Map.of(), options(readOne(connection, dialect, source, "a_opts")));

			// OceanBase refuses DUPLICATE_SCOPE changes inside a tablegroup, so use another table.
			var dupPlain = readOne(connection, dialect, source, "a_dup");
			var dup = dupPlain.clone();
			dup.getSpecifics().put(DUPLICATE_SCOPE, "CLUSTER");
			run(connection, dialect, alter(dialect, dupPlain, dup));
			assertEquals(Map.of(DUPLICATE_SCOPE, "CLUSTER"), options(readOne(connection, dialect, source, "a_dup")));
			run(connection, dialect, alter(dialect, dup, dupPlain));
			assertEquals(Map.of(), options(readOne(connection, dialect, source, "a_dup")));
		}
	}
}
