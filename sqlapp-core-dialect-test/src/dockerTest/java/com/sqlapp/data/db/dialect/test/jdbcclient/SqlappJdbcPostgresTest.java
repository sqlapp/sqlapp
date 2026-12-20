/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.jdbc.client.SqlCallResult;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.WriteException;

class SqlappJdbcPostgresTest extends SqlappJdbcServerTest {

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

	/** By default the driver turns an escaped call into SELECT, which a procedure refuses. */
	@Test
	void callsAProcedureWithTheDriverSetting() throws Exception {
		ddl("CREATE PROCEDURE jc_proc(IN a int, INOUT b int) LANGUAGE plpgsql AS $$ BEGIN b := a * 2; END $$");
		final String call = "{call jc_proc(/*a*/0, /*b*/0)}";
		assertThrows(WriteException.class,
				() -> client.call(call).param("a", 21).inOutParam("b", 0, DataType.INT).execute());
		final String url = dataSource.getJdbcUrl();
		try (Connection connection = DriverManager.getConnection(
				url + (url.contains("?") ? "&" : "?") + "escapeSyntaxCallMode=callIfNoReturn",
				dataSource.getUsername(), dataSource.getPassword())) {
			connection.setAutoCommit(false);
			assertEquals(42, SqlappJdbcClient.builder(connection).build().call(call).param("a", 21)
					.inOutParam("b", 0, DataType.INT).execute().get("b", Integer.class));
		}
	}
}
