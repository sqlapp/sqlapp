/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.postgres.resolver.PostgresDialectResolver;
import dev.sqlapp.data.schemas.Column;

/** Without national types, NCHAR keeps mapping to CHAR. */
class PostgresNationalCharTest {
	@Test
	void nationalCharIsCharWithoutNationalTypes() {
		final var dialect = PostgresDialectResolver.getInstance().getDialect(16, 0, null);
		assertEquals("CHAR(10)", dialect.createSqlBuilder()
				.addTypeDefinition(new Column("C").setDataType(DataType.NCHAR).setLength(10)).toString());
		assertEquals("VARCHAR(10)", dialect.createSqlBuilder()
				.addTypeDefinition(new Column("V").setDataType(DataType.NVARCHAR).setLength(10)).toString());
	}
}
