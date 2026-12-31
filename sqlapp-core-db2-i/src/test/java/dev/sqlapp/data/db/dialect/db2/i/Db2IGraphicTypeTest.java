/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

class Db2IGraphicTypeTest {

	@Test
	void ibmICatalogVargSpellingPreservesVaryingGraphicType() {
		for (var dialect : List.of(new Db2I74(), new Db2I75(), new Db2I76())) {
			var column = new Column("TEXT");
			assertTrue(dialect.setDbType("VARG", 20L, null, column));
			assertEquals(DataType.NVARCHAR, column.getDataType());
			assertEquals(20L, column.getLength());
			assertEquals("VARGRAPHIC(20)", dialect.createSqlBuilder().addTypeDefinition(column).toString());
		}
	}
}
