/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLDataException;

import org.junit.jupiter.api.Test;

class DolphinJdbcTypeHandlerTest {
	@Test
	void readsBooleansWrittenAsDigits() throws Exception {
		assertEquals(Boolean.TRUE, DolphinBooleanJdbcTypeHandler.parse("1"));
		assertEquals(Boolean.FALSE, DolphinBooleanJdbcTypeHandler.parse("0"));
		assertEquals(Boolean.TRUE, DolphinBooleanJdbcTypeHandler.parse("t"));
		assertEquals(Boolean.FALSE, DolphinBooleanJdbcTypeHandler.parse("false"));
		assertNull(DolphinBooleanJdbcTypeHandler.parse(null));
		assertThrows(SQLDataException.class, () -> DolphinBooleanJdbcTypeHandler.parse("2"));
	}

	@Test
	void decodesHexadecimalBinaryText() throws Exception {
		assertArrayEquals(new byte[] { 0, 1, (byte) 0xff }, DolphinBinaryJdbcTypeHandler.decode("\\x0001ff"));
		assertArrayEquals(new byte[] { (byte) 0xab }, DolphinBinaryJdbcTypeHandler.decode("\\xAB"));
		assertArrayEquals(new byte[0], DolphinBinaryJdbcTypeHandler.decode("\\x"));
		assertNull(DolphinBinaryJdbcTypeHandler.decode(null));
		assertThrows(SQLDataException.class, () -> DolphinBinaryJdbcTypeHandler.decode("abc"));
		assertThrows(SQLDataException.class, () -> DolphinBinaryJdbcTypeHandler.decode("\\x0g"));
		assertThrows(SQLDataException.class, () -> DolphinBinaryJdbcTypeHandler.decode("\\x012"));
	}

	@Test
	void theBDialectReadsBinaryAndBooleanColumnsWithTheseHandlers() {
		var b = new OpenGaussB(7, 0, 0);
		for (var type : new dev.sqlapp.data.db.datatype.DataType[] { dev.sqlapp.data.db.datatype.DataType.BINARY,
				dev.sqlapp.data.db.datatype.DataType.VARBINARY, dev.sqlapp.data.db.datatype.DataType.BLOB,
				dev.sqlapp.data.db.datatype.DataType.LONGVARBINARY }) {
			assertInstanceOf(DolphinBinaryJdbcTypeHandler.class, b.getDbDataTypes().getDbType(type).getJdbcTypeHandler(),
					type.toString());
		}
		assertInstanceOf(DolphinBooleanJdbcTypeHandler.class,
				b.getDbDataTypes().getDbType(dev.sqlapp.data.db.datatype.DataType.BOOLEAN).getJdbcTypeHandler());
	}
}
