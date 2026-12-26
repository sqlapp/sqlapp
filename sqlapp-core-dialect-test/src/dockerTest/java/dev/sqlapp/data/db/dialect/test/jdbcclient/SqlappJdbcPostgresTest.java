/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.jdbc.client.SqlCallResult;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.client.WriteException;
import dev.sqlapp.jdbc.client.ImportResult;
import dev.sqlapp.jdbc.client.ImportRoute;

class SqlappJdbcPostgresTest extends FileImportServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new PostgreSQLContainer("postgres:17.9")));
	}

	@Test
	void callsFunctionsWithOutputsAndCursors() throws Exception {
		ddl("""
				CREATE FUNCTION jc_out(IN a int, OUT b int, INOUT c varchar) LANGUAGE plpgsql AS $$
				BEGIN b := a * 2; c := c || '!'; END $$""",
				"CREATE FUNCTION jc_plus(n bigint) RETURNS bigint LANGUAGE sql AS 'SELECT n + 1'", """
						CREATE FUNCTION jc_rows() RETURNS refcursor LANGUAGE plpgsql AS $$
						DECLARE r refcursor; BEGIN OPEN r FOR SELECT generate_series(1, 3); RETURN r; END $$""");
		final SqlCallResult out = client.call("{call jc_out(/*a*/0, /*b*/0, /*c*/'')}").param("a", 21)
				.outParam("b", DataType.INT).inOutParam("c", "x", DataType.VARCHAR).execute();
		assertEquals(42, out.get("b", Integer.class));
		assertEquals("x!", out.get("c", String.class));
		assertEquals(6L, client.call("{/*result*/0 = call jc_plus(/*n*/0)}").param("n", 5L)
				.outParam("result", DataType.BIGINT).execute().get("result", Long.class));
		assertEquals(List.of(1, 2, 3), client.call("{/*rows*/0 = call jc_rows()}").outCursor("rows", Integer.class)
				.execute().cursor("rows", Integer.class));
	}

	/**
	 * By default the driver turns an escaped call into SELECT, which a procedure
	 * refuses.
	 */
	@Test
	void callsAProcedureWithTheDriverSetting() throws Exception {
		ddl("CREATE PROCEDURE jc_proc(IN a int, INOUT b int) LANGUAGE plpgsql AS $$ BEGIN b := a * 2; END $$");
		final String call = "{call jc_proc(/*a*/0, /*b*/0)}";
		assertThrows(WriteException.class,
				() -> client.call(call).param("a", 21).inOutParam("b", 0, DataType.INT).execute());
		final String url = dataSource.getJdbcUrl();
		try (Connection connection = DriverManager.getConnection(
				url + (url.contains("?") ? "&" : "?") + "escapeSyntaxCallMode=callIfNoReturn", dataSource.getUsername(),
				dataSource.getPassword())) {
			connection.setAutoCommit(false);
			assertEquals(42, SqlappJdbcClient.builder(connection).build().call(call).param("a", 21)
					.inOutParam("b", 0, DataType.INT).execute().get("b", Integer.class));
		}
	}

	@Override
	ImportRoute defaultRoute() {
		return ImportRoute.STAGING;
	}

	@Override
	boolean directLoad() {
		return true;
	}

	@Override
	boolean ignoresCase() {
		return false;
	}

	@Test
	void importUsesAnExistingStagingTable() throws Exception {
		ddl("CREATE TABLE \"JC_STAGING\" AS SELECT \"CODE\", \"NAME\" FROM \"JC_EMP\" WHERE 1 = 0");
		assertThrows(IllegalStateException.class, () -> client.inTransaction(tx -> {
			importing(tx, "code,name\nFX1,a\n").matchKey("code").stagingTable("JC_STAGING").merge();
			throw new IllegalStateException("roll back");
		}));
		assertEquals(0, count("FX"));
		final ImportResult result = importing(client, "code,name\nFX1,a\nFX2,b\n").matchKey("code")
				.stagingTable("JC_STAGING").stagingCommitRows(1).merge();
		assertEquals(ImportRoute.STAGING, result.getRoute());
		assertEquals(2, count("FX"));
		assertEquals(0L, client.sql("SELECT COUNT(*) FROM " + quoted("JC_STAGING")).query(Long.class).single());
	}

	/**
	 * Names that reach rows of the target would lose them when the staging is
	 * emptied.
	 */
	@Test
	void importRefusesAStagingTableThatCanShareRowsWithTheTarget() throws Exception {
		importing(client, "code,name\nFY1,a\n").matchKey("code").merge();
		ddl("CREATE VIEW \"JC_EMP_V\" AS SELECT * FROM \"JC_EMP\" WHERE \"CODE\" = 'none'",
				"CREATE TABLE \"JC_EMP_CHILD\" () INHERITS (\"JC_EMP\")",
				"CREATE TABLE \"JC_PARTS\" (\"CODE\" VARCHAR(10), \"NAME\" VARCHAR(30)) PARTITION BY LIST (\"CODE\")");
		try {
			refusedStaging("JC_EMP", "itself");
			refusedStaging("public.JC_EMP", "itself");
			refusedStaging("JC_EMP_V", "ordinary tables");
			refusedStaging("JC_EMP_CHILD", "ordinary tables");
			refusedStaging("JC_PARTS", "ordinary tables");
			refusedStaging("JC_ABSENT", "JC_ABSENT");
		} finally {
			ddl("DROP VIEW \"JC_EMP_V\"", "DROP TABLE \"JC_EMP_CHILD\"", "DROP TABLE \"JC_PARTS\"");
		}
	}

	private void refusedStaging(final String name, final String message) {
		final var e = assertThrows(dev.sqlapp.jdbc.client.ImportException.class,
				() -> importing(client, "code,name\nFY1,x\nFY2,b\n").matchKey("code").stagingTable(name).merge());
		org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains(message), name + ": " + e.getMessage());
		assertEquals(1, count("FY"), name);
	}

	@Test
	void mergeReturnGeneratedValuesOnPostgres16() throws Exception {
		try (PostgreSQLContainer pg16 = new PostgreSQLContainer("postgres:16")) {
			pg16.start();
			final var catalog = (dev.sqlapp.data.schemas.Catalog) dev.sqlapp.jdbc.client.SchemaDeclaration.builder()
					.declare(Dept.class, Emp.class).database("PostgreSQL", 16, 0)
					.nameCase(dev.sqlapp.jdbc.client.SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
			try (Connection connection = DriverManager.getConnection(pg16.getJdbcUrl(), pg16.getUsername(),
					pg16.getPassword())) {
				final var pg16Client = SqlappJdbcClient.builder(connection).schema(catalog).register(Dept.class)
						.register(Emp.class).build();
				final var registry = pg16Client.dialect().createSqlFactoryRegistry();
				try (var statement = connection.createStatement()) {
					for (final var table : catalog.getSchemas().get(0).getTables()) {
						for (final var op : registry.createSql(table, dev.sqlapp.data.db.sql.SqlType.CREATE)) {
							statement.execute(op.getSqlText());
						}
					}
				}
				connection.setAutoCommit(false);
				pg16Client.insert(new Dept(1, "Sales"));
				final var returning = dev.sqlapp.jdbc.client.WriteOptions.defaults().matchKey("code")
						.returnGeneratedValues().expectOne();

				final Emp inserted = new Emp(null, "P16A", "Alice");
				final var insResult = pg16Client.merge(inserted, returning);
				org.junit.jupiter.api.Assertions.assertNotNull(inserted.id);
				assertEquals(java.util.Map.of("ID", inserted.id), insResult.generatedValuesOf(inserted));

				final Emp updated = new Emp(null, "P16A", "Alice B");
				final var updResult = pg16Client.merge(updated, returning);
				assertEquals(inserted.id, updated.id);
				assertEquals(java.util.Map.of("ID", inserted.id), updResult.generatedValuesOf(updated));

				final Emp batchUpd = new Emp(null, "P16A", "Alice C");
				final Emp batchIns = new Emp(null, "P16B", "Bob");
				final var batchResult = pg16Client.batchMerge(List.of(batchUpd, batchIns), returning);
				assertEquals(inserted.id, batchUpd.id);
				org.junit.jupiter.api.Assertions.assertNotNull(batchIns.id);
				assertEquals(java.util.Map.of("ID", inserted.id), batchResult.generatedValuesOf(batchUpd));
				assertEquals(java.util.Map.of("ID", batchIns.id), batchResult.generatedValuesOf(batchIns));
				connection.commit();
			}
		}
	}
}
