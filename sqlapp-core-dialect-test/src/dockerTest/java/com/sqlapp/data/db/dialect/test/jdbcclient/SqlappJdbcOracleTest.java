/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.oracle.OracleContainer;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.jdbc.client.SqlCallResult;

class SqlappJdbcOracleTest extends SqlappJdbcServerTest {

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
				.outParam("d", DataType.TIMESTAMP).outParam("e", DataType.CLOB).outCursor("f", Integer.class)
				.execute();
		assertEquals(42, out.get("b", Integer.class));
		assertEquals("x!", out.get("c", String.class));
		assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5), out.get("d", LocalDateTime.class));
		assertEquals("text", out.get("e", String.class));
		assertEquals(List.of(1, 2, 3), out.cursor("f", Integer.class));
		assertEquals(6L, client.call("{/*result*/0 = call jc_plus(/*n*/0)}").param("n", 5L)
				.outParam("result", DataType.BIGINT).execute().get("result", Long.class));
	}
}
