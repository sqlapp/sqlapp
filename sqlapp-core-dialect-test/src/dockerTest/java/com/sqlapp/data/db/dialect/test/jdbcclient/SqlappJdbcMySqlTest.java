/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import com.sqlapp.jdbc.client.SqlCallResult;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteOptions;

class SqlappJdbcMySqlTest extends SqlappJdbcServerTest {

	@BeforeAll
	void startContainer() throws Exception {
		start(ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4").withUrlParam("useCursorFetch", "true")));
	}

	/** ON DUPLICATE KEY UPDATE cannot be limited to one of several keys. */
	@Override
	@Test
	void mergeOnAUniqueKeyWithNullValues() {
		final WriteException e = assertThrows(WriteException.class,
				() -> client.merge(new Emp(null, "U1", "a"), WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason());
	}

	@Test
	void callsAProcedureWithOutputsAndResultSets() throws Exception {
		ddl("""
				CREATE PROCEDURE jc_out(IN a INT, OUT b INT, INOUT c VARCHAR(10))
				BEGIN
				  SET b = a * 2; SET c = CONCAT(c, '!'); SELECT 1 UNION ALL SELECT 2; SELECT 'z';
				END""");
		final SqlCallResult out = client.call("{call jc_out(/*a*/0, /*b*/0, /*c*/'')}").param("a", 21)
				.outParam("b", DataType.INT).inOutParam("c", "x", DataType.VARCHAR).resultSet(Integer.class)
				.resultSet(String.class).execute();
		assertEquals(42, out.get("b", Integer.class));
		assertEquals("x!", out.get("c", String.class));
		assertEquals(List.of(1, 2), out.rows(Integer.class));
		assertEquals(List.of("z"), out.rows(1, String.class));
	}
}
