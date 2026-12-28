/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

/** A national CHAR beyond the NCHAR limit keeps a national type. */
class SybaseNationalCharTest {
	@Test
	void longNationalCharStaysNational() {
		final var dialect = DialectHolder.defaultDialect;
		final Column column = new Column("C").setDataType(DataType.NCHAR).setLength(5000);
		final String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString();
		assertNotEquals("CHAR(5000)", sql);
		assertEquals(
				dialect.createSqlBuilder()
						.addTypeDefinition(new Column("D").setDataType(DataType.NVARCHAR).setLength(5000)).toString(),
				sql);
		column.setLength(10);
		assertEquals("NCHAR(10)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
	}
}
