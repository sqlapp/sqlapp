/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlTableOptions;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Sequence;

/**
 * Sequence metadata, DDL and recreation on the shared disposable OceanBase CE
 * observer, in databases owned by this class.
 */
class OceanBaseMySqlSequenceTest {
	private static String source;
	private static String target;

	@BeforeAll
	static void start() throws SQLException {
		source = OceanBaseTestServer.createDatabase("sqlapp_obs_");
		target = OceanBaseTestServer.createDatabase("sqlapp_obs_");
	}

	@AfterAll
	static void stop() throws SQLException {
		OceanBaseTestServer.dropDatabase(source);
		OceanBaseTestServer.dropDatabase(target);
	}

	private static void execute(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static long nextValue(final Connection connection, final String database, final String name)
			throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT `" + database + "`.`" + name + "`.NEXTVAL")) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}

	private static Sequence read(final Connection connection, final Dialect dialect, final String database,
			final String name) {
		var reader = dialect.getCatalogReader().getSchemaReader().getSequenceReader();
		reader.setSchemaName(database);
		reader.setObjectName(name);
		var sequences = reader.getAllFull(connection);
		assertEquals(1, sequences.size(), sequences.toString());
		return sequences.getFirst();
	}

	private static void create(final Connection connection, final Dialect dialect, final Sequence sequence)
			throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		for (var operation : registry.createSql(sequence, SqlType.CREATE))
			execute(connection, operation.getSqlText());
	}

	@Test
	void readsWithOneQueryAndRecreatesAtOrAboveTheNextValue() throws Exception {
		try (var connection = OceanBaseTestServer.connect(source, null)) {
			var dialect = assertInstanceOf(OceanBaseMySql42.class,
					DialectResolver.getInstance().getDialect(connection));
			var declared = new Sequence("ob_seq").setStartValue(BigInteger.valueOf(10))
					.setIncrementBy(BigInteger.valueOf(3)).setMinValue(BigInteger.ONE)
					.setMaxValue(BigInteger.valueOf(1000)).setCycle(true).setOrder(true);
			declared.setCacheSize(7);
			declared.setSchemaName(source);
			create(connection, dialect, declared);
			var nocache = new Sequence("ob_nocache").setStartValue(BigInteger.valueOf(-5))
					.setIncrementBy(BigInteger.valueOf(-1)).setMinValue(BigInteger.valueOf(Long.MIN_VALUE))
					.setMaxValue(BigInteger.valueOf(-1));
			nocache.setCacheSize(0);
			nocache.setSchemaName(source);
			create(connection, dialect, nocache);
			assertEquals(10, nextValue(connection, source, "ob_seq"));
			assertEquals(13, nextValue(connection, source, "ob_seq"));
			assertEquals(-5, nextValue(connection, source, "ob_nocache"));

			var reader = dialect.getCatalogReader().getSchemaReader().getSequenceReader();
			reader.setSchemaName(source);
			var count = new AtomicInteger();
			var sequences = reader.getAllFull(CountingJdbc.wrap(connection, text -> true, count)).stream()
					.filter(s -> s.getName().equals("ob_seq") || s.getName().equals("ob_nocache")).toList();
			assertEquals(1, count.get());
			assertEquals(2, sequences.size(), sequences.toString());

			var read = read(connection, dialect, source, "ob_seq");
			assertEquals(source, read.getSchemaName());
			assertEquals(BigInteger.valueOf(3), read.getIncrementBy());
			assertEquals(BigInteger.ONE, read.getMinValue());
			assertEquals(BigInteger.valueOf(1000), read.getMaxValue());
			assertTrue(read.isCycle());
			assertTrue(read.isOrder());
			assertEquals(7, read.getCacheSize());
			assertTrue(read.getNextValue().compareTo(BigInteger.valueOf(16)) >= 0, read.toString());
			var readNocache = read(connection, dialect, source, "ob_nocache");
			assertEquals(0, readNocache.getCacheSize());
			assertEquals(BigInteger.valueOf(-1), readNocache.getIncrementBy());
			assertEquals(BigInteger.valueOf(-6), readNocache.getNextValue());

			for (var original : new Sequence[] { read, readNocache }) {
				Sequence restored = SchemaUtils.readXml(new java.io.StringReader(original.asXml()));
				restored.setSchemaName(target);
				create(connection, dialect, restored);
				var reread = read(connection, dialect, target, original.getName());
				assertTrue(
						original.equals(reread.clone().setSchemaName(source),
								new DefaultSchemaEqualsHandler().setCompareSequenceValues(true)),
						reread + " vs " + original);
			}
			assertTrue(nextValue(connection, target, "ob_seq") >= 16);
			assertEquals(-6, nextValue(connection, target, "ob_nocache"));
		}
	}

	@Test
	void alterChangesOptionsAndRestartsInPlace() throws Exception {
		try (var connection = OceanBaseTestServer.connect(source, null)) {
			var dialect = DialectResolver.getInstance().getDialect(connection);
			var sequence = new Sequence("ob_alter").setStartValue(BigInteger.ONE).setMaxValue(BigInteger.valueOf(100));
			sequence.setCacheSize(20);
			sequence.setSchemaName(source);
			create(connection, dialect, sequence);
			var original = read(connection, dialect, source, "ob_alter");
			var changed = original.clone().setMaxValue((BigInteger) null).setIncrementBy(BigInteger.valueOf(4))
					.setNextValue(BigInteger.valueOf(500));
			changed.setCacheSize(0);
			var difference = original.diff(changed, new DefaultSchemaEqualsHandler().setCompareSequenceValues(true));
			var registry = dialect.createSqlFactoryRegistry();
			registry.getOptions().setDecorateSchemaName(true);
			for (var operation : registry.getSqlFactory(difference).createDiffSql(difference))
				execute(connection, operation.getSqlText());
			var altered = read(connection, dialect, source, "ob_alter");
			assertEquals(BigInteger.valueOf(Long.MAX_VALUE), altered.getMaxValue());
			assertEquals(BigInteger.valueOf(4), altered.getIncrementBy());
			// The stored NOMAXVALUE is one beyond BIGINT; the read model recreates.
			restoredInTarget(connection, dialect, altered);
			assertEquals(0, altered.getCacheSize());
			assertEquals(500, nextValue(connection, source, "ob_alter"));
		}
	}

	private static void restoredInTarget(final Connection connection, final Dialect dialect, final Sequence sequence)
			throws SQLException {
		var copy = sequence.clone();
		copy.setSchemaName(target);
		create(connection, dialect, copy);
		assertEquals(BigInteger.valueOf(Long.MAX_VALUE),
				read(connection, dialect, target, copy.getName()).getMaxValue());
	}

	@Test
	void unprivilegedUsersSkipSequencesAndStorageOptionsAndStillReadTables() throws Exception {
		String user = "sqlapp_ob_" + Long.toHexString(System.nanoTime());
		try (var admin = OceanBaseTestServer.connect(source, null)) {
			execute(admin, "CREATE TABLE ob_visible(id INT PRIMARY KEY) COMPRESSION='lz4_1.0'");
			execute(admin, "CREATE SEQUENCE ob_hidden");
			execute(admin, "CREATE USER '" + user + "' IDENTIFIED BY 'sqlapp-test'");
			execute(admin, "GRANT ALL ON `" + source + "`.* TO '" + user + "'");
			try {
				var properties = new java.util.Properties();
				properties.setProperty("user", OceanBaseTestServer.login(user));
				properties.setProperty("password", "sqlapp-test");
				try (var limited = java.sql.DriverManager.getConnection(OceanBaseTestServer.url(source, null),
						properties)) {
					var dialect = DialectResolver.getInstance().getDialect(limited);
					var reader = dialect.getCatalogReader().getSchemaReader();
					reader.setSchemaName(source);
					var schema = reader.getAllFull(limited).stream().filter(s -> source.equalsIgnoreCase(s.getName()))
							.findFirst().orElseThrow();
					var visible = schema.getTables().get("ob_visible");
					assertNotNull(visible);
					assertNull(visible.getSpecifics().get(OceanBaseMySqlTableOptions.COMPRESSION),
							"The internal catalog needs privileges; options are skipped with a warning");
					assertTrue(schema.getSequences().isEmpty(), schema.getSequences().toString());
				}
			} finally {
				execute(admin, "DROP USER '" + user + "'");
			}
		}
	}
}
