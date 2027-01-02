/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.saphana;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import com.sap.db.jdbcext.DataSourceSAP;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Event;
import dev.sqlapp.data.schemas.PublicDbLink;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

/** Column masks, views, scheduler jobs and remote sources. Disposable container only. */
class SapHanaSchemaObjectDockerTest {
	private static final String PASSWORD = "HxeTest9xA";

	@Test
	void recreatesSchemaObjects() throws Exception {
		try (var container = new GenericContainer<>("saplabs/hanaexpress:2.00.088.00.20251110.1")
				.withCopyToContainer(Transferable.of("{\"master_password\":\"" + PASSWORD + "\"}"), "/hana/password.json")
				.withCommand("--passwords-url", "file:///hana/password.json", "--agree-to-sap-license",
						"--dont-check-system")
				.withExposedPorts(39041)
				.withCreateContainerCmdModifier(
						command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
				.waitingFor(Wait.forLogMessage(".*Startup finished.*", 1).withStartupTimeout(Duration.ofMinutes(15)))) {
			container.start();
			var source = new DataSourceSAP();
			source.setUrl("jdbc:sap://" + container.getHost() + ":" + container.getMappedPort(39041)
					+ "/?databaseName=HXE");
			source.setUser("SYSTEM");
			source.setPassword(PASSWORD);
			try (var connection = source.getConnection()) {
				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				execute(connection, "CREATE SCHEMA \"My S\"");
				masks(connection, dialect);
				views(connection, dialect);
				jobs(connection, dialect);
				remoteSources(connection, dialect);
			}
		}
	}

	private static void masks(Connection connection, Dialect dialect) throws SQLException {
		execute(connection, "CREATE COLUMN TABLE \"My S\".\"m 1\" (ID INTEGER PRIMARY KEY, CARD NVARCHAR(20),"
				+ " \"n 1\" NVARCHAR(20), P NVARCHAR(5)) PARTITION BY HASH (ID) PARTITIONS 2 PAGE LOADABLE"
				+ " WITH MASK (CARD USING 'XX-' || RIGHT(CARD, 2), \"n 1\" USING 'it''s')");
		Table read = table(connection, dialect, "m 1");
		assertEquals("'XX-' || RIGHT(CARD, 2)", read.getColumns().get("CARD").getMaskingFunction());
		assertEquals("'it''s'", read.getColumns().get("n 1").getMaskingFunction());
		assertNull(read.getColumns().get("P").getMaskingFunction());
		assertNull(read.getSpecifics().get("MASK_MODE"));
		execute(connection, "DROP TABLE \"My S\".\"m 1\"");
		run(connection, registry(dialect).createSql(read, SqlType.CREATE));
		Table copy = table(connection, dialect, "m 1");
		assertMasks(read, copy);

		Table target = copy.clone();
		target.getColumns().get("CARD").setMaskingFunction("'zz'");
		target.getColumns().get("n 1").setMaskingFunction(null);
		target.getColumns().get("P").setMaskingFunction("'*'");
		run(connection, registry(dialect).createSql(copy.diff(target), SqlType.ALTER));
		Table changed = table(connection, dialect, "m 1");
		assertMasks(target, changed);

		Table sessionUser = changed.clone();
		sessionUser.getSpecifics().put("MASK_MODE", "SESSION USER");
		sessionUser.getColumns().get("n 1").setMaskingFunction("'?'");
		run(connection, registry(dialect).createSql(changed.diff(sessionUser), SqlType.ALTER));
		Table result = table(connection, dialect, "m 1");
		assertEquals("SESSION USER", result.getSpecifics().get("MASK_MODE"));
		assertMasks(sessionUser, result);

		// Another user without UNMASKED sees the masked value
		execute(connection, "INSERT INTO \"My S\".\"m 1\" VALUES (1, '1234', 'name', 'p')");
		execute(connection, "CREATE USER READER1 PASSWORD \"Abcd1234X\" NO FORCE_FIRST_PASSWORD_CHANGE");
		execute(connection, "GRANT SELECT ON \"My S\".\"m 1\" TO READER1");
		var source = new DataSourceSAP();
		source.setUrl(connection.getMetaData().getURL());
		source.setUser("READER1");
		source.setPassword("Abcd1234X");
		try (var other = source.getConnection();
				var rs = other.createStatement().executeQuery("SELECT CARD, \"n 1\", P FROM \"My S\".\"m 1\"")) {
			assertTrue(rs.next());
			assertEquals(List.of("zz", "?", "*"), List.of(rs.getString(1), rs.getString(2), rs.getString(3)));
		}
	}

	private static void assertMasks(Table expected, Table actual) {
		for (var column : expected.getColumns())
			assertEquals(column.getMaskingFunction(), actual.getColumns().get(column.getName()).getMaskingFunction());
	}

	private static void views(Connection connection, Dialect dialect) throws SQLException {
		String from = " AS SELECT ID, CARD FROM \"My S\".\"m 1\"";
		execute(connection, "CREATE VIEW \"My S\".PLAIN (A, \"b b\")" + from);
		execute(connection, "CREATE VIEW \"My S\".MASKED (A, B)" + from + " WITH MASK (B USING 'v')");
		execute(connection, "CREATE VIEW \"My S\".READONLY1" + from + " WITH READ ONLY");
		execute(connection, "CREATE VIEW \"My S\".GROUPED (C, N) AS SELECT CARD, COUNT(*) FROM \"My S\".\"m 1\""
				+ " GROUP BY CARD");
		execute(connection, "CREATE VIEW \"My S\".CHECKED" + from + " WITH STRUCTURED PRIVILEGE CHECK");
		for (String name : List.of("PLAIN", "MASKED", "READONLY1", "GROUPED", "CHECKED")) {
			View before = view(connection, dialect, name);
			execute(connection, "DROP VIEW \"My S\"." + name);
			run(connection, registry(dialect).createSql(before, SqlType.CREATE));
			View after = view(connection, dialect, name);
			assertEquals(before.getStatement(), after.getStatement());
			assertEquals(before.getSpecifics(), after.getSpecifics());
			assertEquals(before.getColumns().stream().map(c -> c.getName()).toList(),
					after.getColumns().stream().map(c -> c.getName()).toList());
			assertMasks(before, after);
		}
		assertEquals("'v'", view(connection, dialect, "MASKED").getColumns().get("B").getMaskingFunction());
	}

	private static void jobs(Connection connection, Dialect dialect) throws SQLException {
		execute(connection, "CREATE PROCEDURE \"My S\".\"pr 1\" (IN I INTEGER, IN S NVARCHAR(20), IN D DATE,"
				+ " IN \"b1\" BOOLEAN, IN N DOUBLE) LANGUAGE SQLSCRIPT AS BEGIN SELECT 1 FROM DUMMY; END");
		execute(connection, "CREATE PROCEDURE \"My S\".P0 LANGUAGE SQLSCRIPT AS BEGIN SELECT 1 FROM DUMMY; END");
		execute(connection, "CREATE SCHEDULER JOB \"My S\".\"job 1\" CRON '* * * * 1 0 0'"
				+ " FROM '2027-02-01 01:02:03.1234567' UNTIL '2090-01-01 00:00:00' ENABLE PROCEDURE \"My S\".\"pr 1\""
				+ " PARAMETERS S='a''b', I=1, D=NULL, \"b1\"=TRUE, N=2.5");
		execute(connection, "COMMENT ON SCHEDULER JOB \"My S\".\"job 1\" IS 'it''s'");
		execute(connection, "CREATE SCHEDULER JOB \"My S\".JOB2 CRON '* * * * 2 0 0' DISABLE PROCEDURE \"My S\".P0");
		Event job = job(connection, dialect, "job 1");
		assertEquals("PROCEDURE \"My S\".\"pr 1\" PARAMETERS \"I\"=1, \"S\"='a''b', \"D\"=NULL, \"b1\"=TRUE, \"N\"=2.5",
				String.join("\n", job.getStatement()));
		assertEquals("* * * * 1 0 0", job.getSpecifics().get("CRON"));
		assertEquals("2027-02-01T01:02:03.123456700", job.getStarts().toString());
		assertEquals("it's", job.getRemarks());
		assertEquals("SYSTEM", job.getDefiner());
		assertTrue(job.isEnabled());
		for (String name : List.of("job 1", "JOB2")) {
			Event before = job(connection, dialect, name);
			run(connection, registry(dialect).createSql(before, SqlType.DROP));
			run(connection, registry(dialect).createSql(before, SqlType.CREATE));
			assertTrue(before.equals(job(connection, dialect, name)), name);
		}
		assertFalse(job(connection, dialect, "JOB2").isEnabled());
		Event changed = job.clone();
		changed.setEnabled(false);
		changed.getSpecifics().put("CRON", "* * * * 3 0 0");
		run(connection, registry(dialect).createSql(job.diff(changed)));
		assertTrue(changed.equals(job(connection, dialect, "job 1")));
	}

	private static void remoteSources(Connection connection, Dialect dialect) throws SQLException {
		PublicDbLink source = new PublicDbLink("rs 1").setDriverClassName("hanaodbc")
				.setDataSource("ServerNode=h:30015;Driver=libodbcHDB.so").setUserId("U 1").setPassword("Ab;c'1\"234");
		source.setDialect(dialect);
		run(connection, registry(dialect).createSql(source, SqlType.CREATE));
		source.setName("RS2").setUserId(null).setPassword(null);
		run(connection, registry(dialect).createSql(source, SqlType.CREATE));
		PublicDbLink secured = remoteSource(connection, dialect, "rs 1");
		assertEquals("hanaodbc", secured.getDriverClassName());
		assertEquals("PASSWORD", secured.getSpecifics().get("CREDENTIAL_TYPE"));
		assertNull(secured.getPassword());
		assertFalse(secured.getDataSource().contains("234"));
		assertThrows(IllegalArgumentException.class, () -> registry(dialect).createSql(secured, SqlType.CREATE));
		PublicDbLink open = remoteSource(connection, dialect, "RS2");
		assertNull(open.getSpecifics().get("CREDENTIAL_TYPE"));
		run(connection, registry(dialect).createSql(open, SqlType.DROP));
		run(connection, registry(dialect).createSql(open, SqlType.CREATE));
		assertTrue(open.equals(remoteSource(connection, dialect, "RS2")));
	}

	private static SqlFactoryRegistry registry(Dialect dialect) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry;
	}

	private static Table table(Connection connection, Dialect dialect, String name) {
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName("My S");
		reader.setObjectName(name);
		return reader.getAllFull(connection).getFirst();
	}

	private static View view(Connection connection, Dialect dialect, String name) {
		var reader = dialect.getCatalogReader().getSchemaReader().getViewReader();
		reader.setSchemaName("My S");
		reader.setObjectName(name);
		return (View) reader.getAllFull(connection).getFirst();
	}

	private static Event job(Connection connection, Dialect dialect, String name) {
		var reader = dialect.getCatalogReader().getSchemaReader().getEventReader();
		reader.setSchemaName("My S");
		reader.setObjectName(name);
		var jobs = reader.getAllFull(connection);
		assertEquals(1, jobs.size());
		return jobs.getFirst();
	}

	private static PublicDbLink remoteSource(Connection connection, Dialect dialect, String name) {
		var reader = dialect.getCatalogReader().getPublicDbLinkReader();
		reader.setObjectName(name);
		var sources = reader.getAllFull(connection);
		assertEquals(1, sources.size());
		return sources.getFirst();
	}

	private static void run(Connection connection, List<SqlOperation> operations) throws SQLException {
		assertFalse(operations.isEmpty());
		for (var operation : operations)
			execute(connection, operation.getSqlText());
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		} catch (SQLException e) {
			throw new SQLException(e.getMessage() + ": " + sql, e);
		}
	}
}
