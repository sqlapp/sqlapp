/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import com.mysql.cj.jdbc.MysqlDataSource;

import dev.sqlapp.data.db.command.ExportSchemaXmlCommand;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext.StatementTables;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext.TableInfo;
import oracle.jdbc.pool.OracleDataSource;

/**
 * The tables of real statement texts are found in the Schema XML that
 * {@code exportSchemaXml} writes for the same database.
 */
class SlowQuerySchemaFileDockerTest {

	private static final String JOIN = "SELECT o.id, (SELECT MAX(i.id) FROM items i) FROM orders o "
			+ "LEFT JOIN sales s ON s.id = o.id WHERE o.note = 'SECRET'";

	private static final String VIEW = "CREATE VIEW v_orders AS SELECT o.id FROM orders o "
			+ "JOIN sales s ON s.id = o.id WHERE o.note <> 'from secret'";

	private static final String OUTER_VIEW = "CREATE VIEW v_outer AS SELECT v.id FROM v_orders v JOIN items i ON i.id = v.id";

	@TempDir
	Path tempDir;

	@Test
	void postgres() throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer("postgres:17").withCommand("postgres", "-c",
				"shared_preload_libraries=pg_stat_statements")) {
			container.start();
			PGSimpleDataSource dataSource = new PGSimpleDataSource();
			dataSource.setUrl(container.getJdbcUrl());
			dataSource.setUser(container.getUsername());
			dataSource.setPassword(container.getPassword());
			execute(dataSource, "CREATE EXTENSION pg_stat_statements",
					"CREATE TABLE orders (id int PRIMARY KEY, note varchar(50))", "CREATE INDEX ix_note ON orders (note)",
					"CREATE TABLE items (id int PRIMARY KEY)",
					"CREATE TABLE sales (id int) PARTITION BY RANGE (id)",
					"CREATE TABLE sales1 PARTITION OF sales FOR VALUES FROM (0) TO (100)",
					"INSERT INTO orders SELECT g, 'n' FROM generate_series(1, 200) g",
					"INSERT INTO sales SELECT g FROM generate_series(1, 50) g", VIEW, OUTER_VIEW);
			// A session adds its own rows again when it ends after ANALYZE
			execute(dataSource, "ANALYZE");
			verify(dataSource, "public", 200, 50);
		}
	}

	@Test
	void mysql() throws Exception {
		try (MySQLContainer container = new MySQLContainer("mysql:8.4")) {
			container.start();
			MysqlDataSource dataSource = new MysqlDataSource();
			dataSource.setURL(container.getJdbcUrl());
			dataSource.setUser("root");
			dataSource.setPassword(container.getPassword());
			verifyMySql(dataSource, container.getDatabaseName());
		}
	}

	@Test
	void mariadb() throws Exception {
		try (MariaDBContainer container = new MariaDBContainer("mariadb:11.4").withUrlParam("sslMode", "disable")
				.withCommand("--performance-schema=ON")) {
			container.start();
			MariaDbDataSource dataSource = new MariaDbDataSource(container.getJdbcUrl());
			dataSource.setUser("root");
			dataSource.setPassword(container.getPassword());
			verifyMySql(dataSource, container.getDatabaseName());
		}
	}

	private void verifyMySql(DataSource dataSource, String database) throws Exception {
		execute(dataSource, "CREATE TABLE orders (id int PRIMARY KEY, note varchar(50), KEY ix_note (note))",
				"CREATE TABLE items (id int PRIMARY KEY)", "CREATE TABLE user (id int PRIMARY KEY)",
				"CREATE TABLE sales (id int) PARTITION BY RANGE (id) (PARTITION p1 VALUES LESS THAN (100))",
				"INSERT INTO orders WITH RECURSIVE g AS (SELECT 1 n UNION ALL SELECT n + 1 FROM g WHERE n < 200) "
						+ "SELECT n, 'n' FROM g",
				"INSERT INTO sales SELECT id FROM orders WHERE id <= 50",
				VIEW, OUTER_VIEW,
				// The digest has SYSTEM_USER for this name
				"SELECT id FROM user");
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.executeQuery("ANALYZE TABLE orders, items, sales").close();
		}
		SlowQuerySchemaContext context = verify(dataSource, database, 200, 50);
		assertTrue(context.tables().containsKey(database + ".user"), context.tables().keySet().toString());
	}

	@Test
	void sqlServer() throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest")
				.acceptLicense()) {
			container.start();
			SQLServerDataSource dataSource = new SQLServerDataSource();
			dataSource.setURL(container.getJdbcUrl());
			dataSource.setUser(container.getUsername());
			dataSource.setPassword(container.getPassword());
			execute(dataSource, "CREATE DATABASE shop", "ALTER DATABASE shop SET QUERY_STORE = ON "
					+ "(OPERATION_MODE = READ_WRITE, QUERY_CAPTURE_MODE = ALL)");
			dataSource.setDatabaseName("shop");
			execute(dataSource, "CREATE PARTITION FUNCTION pf (int) AS RANGE RIGHT FOR VALUES (20)",
					"CREATE PARTITION SCHEME ps AS PARTITION pf ALL TO ([PRIMARY])",
					"CREATE TABLE orders (id int CONSTRAINT pk_orders PRIMARY KEY, note varchar(50))",
					"CREATE INDEX ix_note ON orders (note)", "CREATE TABLE items (id int PRIMARY KEY)",
					"CREATE TABLE sales (id int) ON ps (id)",
					"INSERT INTO orders SELECT TOP 200 ROW_NUMBER() OVER (ORDER BY (SELECT 1)), 'n' FROM sys.all_columns",
					"INSERT INTO sales SELECT id FROM orders WHERE id <= 50", VIEW, OUTER_VIEW,
					"CREATE SYNONYM ord FOR dbo.orders");
			verifySynonyms(dataSource, verify(dataSource, "dbo", 200, 50), "dbo.orders", "ord");
		}
	}

	@Test
	void oracle() throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>("gvenzl/oracle-free:23-slim-faststart")
				.withExposedPorts(1521).withEnv("ORACLE_PASSWORD", "Test_1234").withEnv("APP_USER", "test")
				.withEnv("APP_USER_PASSWORD", "Test_1234")
				.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String url = "jdbc:oracle:thin:@//" + container.getHost() + ":" + container.getMappedPort(1521) + "/FREEPDB1";
			OracleDataSource sys = new OracleDataSource();
			sys.setURL(url);
			sys.setUser("sys as sysdba");
			sys.setPassword("Test_1234");
			execute(sys, "GRANT SELECT_CATALOG_ROLE, CREATE VIEW, CREATE SYNONYM, CREATE PUBLIC SYNONYM TO test");
			OracleDataSource dataSource = new OracleDataSource();
			dataSource.setURL(url);
			dataSource.setUser("test");
			dataSource.setPassword("Test_1234");
			execute(dataSource, "CREATE TABLE orders (id NUMBER CONSTRAINT pk_orders PRIMARY KEY, note VARCHAR2(50))",
					"CREATE INDEX ix_note ON orders (note)", "CREATE TABLE items (id NUMBER PRIMARY KEY)",
					"CREATE TABLE sales (id NUMBER) PARTITION BY RANGE (id) (PARTITION p1 VALUES LESS THAN (100))",
					"INSERT INTO orders SELECT LEVEL, 'n' FROM dual CONNECT BY LEVEL <= 200",
					"INSERT INTO sales SELECT id FROM orders WHERE id <= 50",
					"BEGIN DBMS_STATS.GATHER_SCHEMA_STATS(USER); END;", VIEW, OUTER_VIEW, "CREATE SYNONYM ord FOR orders",
					"CREATE PUBLIC SYNONYM pub_ord FOR orders");
			verifySynonyms(dataSource, verify(dataSource, "TEST", 200, 50), "TEST.ORDERS", "ord", "pub_ord");
		}
	}

	private SlowQuerySchemaContext verify(DataSource dataSource, String schema, long orders, long sales) throws Exception {
		ExportSchemaXmlCommand export = new ExportSchemaXmlCommand();
		export.setDataSource(dataSource);
		export.setOutputDirectory(tempDir.toFile());
		export.setOutputFileName("schema.xml");
		export.setIncludeSchemas(schema);
		export.setDumpRows(false);
		export.run();
		// After the export, whose queries can push the statement out of the shared pool of Oracle
		execute(dataSource, JOIN, "SELECT COUNT(*) FROM v_outer");
		if (dataSource instanceof SQLServerDataSource) {
			execute(dataSource, "EXEC sp_query_store_flush_db");
		}

		ReportSlowQueriesCommand report = report(dataSource);
		SlowQuerySchemaContext context = report.getSchemaContext();
		StatementTables join = null;
		for (int i = 0; i < context.statements().size(); i++) {
			String text = report.getReport().statements().get(i).maskedText();
			if (text != null && text.replace("`", "").contains("LEFT JOIN sales")) {
				join = context.statements().get(i);
			}
		}
		assertNotNull(join, "the statement is in the report");
		assertEquals(List.of(schema + ".items", schema + ".orders", schema + ".sales"),
				join.tables().stream().map(name -> lower(name, schema)).sorted().toList());
		assertTrue(join.notFound().isEmpty() && join.ambiguous().isEmpty(), join.toString());
		TableInfo table = table(context, schema, "orders");
		assertEquals(orders, table.rows());
		assertEquals("id", String.join(",", table.primaryKey()).toLowerCase());
		assertEquals(List.of("ix_note [note]"),
				table.indexes().stream().map(i -> (i.name() + " " + i.columns()).toLowerCase()).toList());
		assertEquals(null, table.partitionType());
		TableInfo partitioned = table(context, schema, "sales");
		assertEquals(sales, partitioned.rows());
		assertEquals("[id]", partitioned.partitionKey().toString().toLowerCase());
		assertTrue(Files.readString(tempDir.resolve("report.html")).contains("Tables of the Statements"));
		TableInfo view = table(context, schema, "v_outer");
		assertEquals("VIEW", view.type());
		assertEquals(List.of(schema + ".items", schema + ".orders", schema + ".sales"),
				view.baseTables().stream().map(name -> lower(name, schema)).sorted().toList());
		assertTrue(view.baseTablesNotFound().isEmpty(), view.toString());
		return context;
	}

	private ReportSlowQueriesCommand report(DataSource dataSource) {
		ReportSlowQueriesCommand report = new ReportSlowQueriesCommand();
		report.setDataSource(dataSource);
		report.setSchemaFile(tempDir.resolve("schema.xml").toFile());
		report.setReportFile(tempDir.resolve("report.json").toFile());
		report.setHtmlReportFile(tempDir.resolve("report.html").toFile());
		report.run();
		return report;
	}

	private void verifySynonyms(DataSource dataSource, SlowQuerySchemaContext before, String table, String... synonyms)
			throws Exception {
		assertTrue(before.statements().stream().noneMatch(s -> s.synonyms().containsKey(synonyms[0])));
		for (String synonym : synonyms) {
			execute(dataSource, "SELECT MAX(id) FROM " + synonym);
		}
		if (dataSource instanceof SQLServerDataSource) {
			execute(dataSource, "EXEC sp_query_store_flush_db");
		}
		SlowQuerySchemaContext context = report(dataSource).getSchemaContext();
		for (String synonym : synonyms) {
			StatementTables used = context.statements().stream().filter(s -> s.synonyms().containsKey(synonym)).findFirst()
					.orElseThrow(() -> new AssertionError(synonym + ": " + context.statements()));
			assertEquals(table, used.synonyms().get(synonym));
			assertEquals(List.of(table), used.tables());
		}
	}

	private static TableInfo table(SlowQuerySchemaContext context, String schema, String name) {
		return context.tables().values().stream().filter(t -> lower(t.name(), schema).equals(schema + "." + name))
				.findFirst().orElseThrow();
	}

	private static String lower(String name, String schema) {
		return schema + name.substring(schema.length()).toLowerCase();
	}

	private static void execute(DataSource dataSource, String... statements) throws Exception {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (String sql : statements) {
				statement.execute(sql);
			}
		}
	}
}
