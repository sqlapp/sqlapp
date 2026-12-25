/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.jdbc.client.SqlCallResult;
import dev.sqlapp.jdbc.client.WriteException;
import dev.sqlapp.jdbc.client.WriteOptions;
import dev.sqlapp.jdbc.client.ImportException;
import dev.sqlapp.jdbc.client.ImportRoute;
import dev.sqlapp.jdbc.client.StagingMode;

class SqlappJdbcMySqlTest extends FileImportServerTest {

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

	@Override
	ImportRoute defaultRoute() {
		return ImportRoute.STAGING;
	}

	@Override
	boolean directLoad() {
		return false;
	}

	@Override
	boolean ignoresCase() {
		return true;
	}

	/** ON DUPLICATE KEY UPDATE cannot be limited to one of several keys. */
	@Override
	@Test
	void importWithoutAStagingTable() {
		final ImportException e = assertThrows(ImportException.class,
				() -> importing(client, "code,name\nFH1,new\n").matchKey("code").staging(StagingMode.NONE).merge());
		assertEquals(ImportException.Reason.UNSUPPORTED, e.getReason());
	}

	/**
	 * The match key is the primary key; another unique key must not be updated
	 * instead.
	 */
	@Test
	void importDoesNotMatchAnotherUniqueKey() {
		client.insert(new Emp(null, "FY1", "old"));
		assertThrows(ImportException.class,
				() -> importing(client, "id,code,name\n900100,FY1,new\n").keepIdentity().merge());
		assertEquals("old", find("FY1").name);
	}
}
