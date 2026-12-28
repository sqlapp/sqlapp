/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.oracle.OracleContainer;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.jdbc.client.SqlCallResult;
import dev.sqlapp.jdbc.client.ImportResult;
import dev.sqlapp.jdbc.client.ImportRoute;

class SqlappJdbcOracleTest extends FileImportServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new OracleContainer("gvenzl/oracle-free:23-slim-faststart")));
	}

	@Test
	void callsRoutinesWithOutputsAndCursors() throws Exception {
		ddl("""
				CREATE PROCEDURE jc_out(a IN NUMBER, b OUT NUMBER, c IN OUT VARCHAR2, d OUT TIMESTAMP, e OUT CLOB,
				  f OUT SYS_REFCURSOR) AS
				BEGIN
				  b := a * 2; c := c || '!'; d := TIMESTAMP '2026-01-02 03:04:05'; e := 'text';
				  OPEN f FOR SELECT LEVEL FROM DUAL CONNECT BY LEVEL <= 3;
				END;""", "CREATE FUNCTION jc_plus(n IN NUMBER) RETURN NUMBER AS BEGIN RETURN n + 1; END;");
		final SqlCallResult out = client.call("{call jc_out(/*a*/0, /*b*/0, /*c*/'', /*d*/'', /*e*/'', /*f*/0)}")
				.param("a", 21).outParam("b", DataType.INT).inOutParam("c", "x", DataType.VARCHAR)
				.outParam("d", DataType.TIMESTAMP).outParam("e", DataType.CLOB).outCursor("f", Integer.class).execute();
		assertEquals(42, out.get("b", Integer.class));
		assertEquals("x!", out.get("c", String.class));
		assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5), out.get("d", LocalDateTime.class));
		assertEquals("text", out.get("e", String.class));
		assertEquals(List.of(1, 2, 3), out.cursor("f", Integer.class));
		assertEquals(6L, client.call("{/*result*/0 = call jc_plus(/*n*/0)}").param("n", 5L)
				.outParam("result", DataType.BIGINT).execute().get("result", Long.class));
	}

	@Override
	ImportRoute defaultRoute() {
		return ImportRoute.JDBC_BATCH;
	}

	@Override
	boolean directLoad() {
		return false;
	}

	@Override
	boolean ignoresCase() {
		return false;
	}

	@Test
	void importUsesAnExistingStagingTable() throws Exception {
		ddl("CREATE GLOBAL TEMPORARY TABLE \"JC_STAGING\" ON COMMIT PRESERVE ROWS AS SELECT \"CODE\", \"NAME\" FROM \"JC_EMP\" WHERE 1 = 0");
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
				"CREATE SYNONYM \"JC_EMP_S\" FOR \"JC_EMP\"");
		try {
			refusedStaging("JC_EMP", "itself");
			refusedStaging(client.sql("SELECT USER FROM DUAL").query(String.class).single() + ".JC_EMP", "itself");
			refusedStaging("JC_EMP_S", "itself");
			refusedStaging("JC_EMP_V", "must be a local table");
			refusedStaging("JC_ABSENT", "ORA-");
		} finally {
			ddl("DROP VIEW \"JC_EMP_V\"", "DROP SYNONYM \"JC_EMP_S\"");
		}
	}

	private void refusedStaging(final String name, final String message) {
		final var e = assertThrows(dev.sqlapp.jdbc.client.ImportException.class,
				() -> importing(client, "code,name\nFY1,x\nFY2,b\n").matchKey("code").stagingTable(name).merge());
		org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains(message), name + ": " + e.getMessage());
		assertEquals(1, count("FY"), name);
	}
}
