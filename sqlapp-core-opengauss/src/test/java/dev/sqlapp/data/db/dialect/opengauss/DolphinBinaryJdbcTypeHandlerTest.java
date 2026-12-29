/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

class DolphinBinaryJdbcTypeHandlerTest {

	@Test
	void getObjectByIndexAndLabelReadsBytesAndSqlNull() throws Exception {
		final ResultSet hexRows = stubResultSet("\\x414243");
		final ResultSet nullRows = stubResultSet(null);
		final byte[] expected = "ABC".getBytes(StandardCharsets.UTF_8);

		for (final DataType type : new DataType[] { DataType.BINARY, DataType.VARBINARY, DataType.BLOB }) {
			final DolphinBinaryJdbcTypeHandler handler = new DolphinBinaryJdbcTypeHandler(type);
			assertArrayEquals(expected, (byte[]) handler.getObject(hexRows, 1));
			assertArrayEquals(expected, (byte[]) handler.getObject(hexRows, "payload"));
			assertNull(handler.getObject(nullRows, 1));
			assertNull(handler.getObject(nullRows, "payload"));
		}
	}

	private static ResultSet stubResultSet(final String value) {
		return (ResultSet) Proxy.newProxyInstance(
				ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class },
				(proxy, method, args) -> {
					if ("getString".equals(method.getName())) {
						return value;
					}
					return null;
				});
	}
}
