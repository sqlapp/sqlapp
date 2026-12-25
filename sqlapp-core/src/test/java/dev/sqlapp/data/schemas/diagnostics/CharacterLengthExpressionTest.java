/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.diagnostics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.CharacterSemantics;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class CharacterLengthExpressionTest {
	@Test
	void legacyFunctionImplementationsRetainTheirSql() {
		Dialect dialect = new Dialect(() -> null) {
			@Override
			public String getCharacterLengthFunction() {
				return "CHAR_LENGTH";
			}
		};
		var table = table();
		var plan = LiveDataChecks.typeChange("finding", "DDL003", "change", table,
				table.getColumns().getFirst(), table.getColumns().getFirst().clone().setLength(2));
		assertEquals("CHAR_LENGTH(NAME)", dialect.getCharacterLengthExpression(null, "NAME"));
		assertEquals("SELECT COUNT(*) FROM T WHERE CHAR_LENGTH(NAME) > 2",
				LiveDataChecks.sql(dialect, dialect.getCharacterLengthFunction(), plan, plan.specs().getFirst()));
	}

	@Test
	void columnAwareExpressionUsesTheCapturedSourceDeclaration() {
		Dialect dialect = new Dialect(() -> null) {
			@Override
			public String getCharacterLengthExpression(Column column, String expression) {
				assertEquals(DataType.VARCHAR, column.getDataType());
				return "CHAR_LENGTH(CAST(" + expression + " AS VARCHAR(100)))";
			}
		};
		var table = table();
		var before = table.getColumns().getFirst();
		var plan = LiveDataChecks.typeChange("finding", "DDL003", "change", table, before,
				before.clone().setLength(2));
		before.setDataType(DataType.INT);
		assertNull(dialect.getCharacterLengthFunction());
		assertEquals("SELECT COUNT(*) FROM T WHERE CHAR_LENGTH(CAST(NAME AS VARCHAR(100))) > 2",
				LiveDataChecks.sql(dialect, null, plan, plan.specs().getFirst()));
	}

	private Table table() {
		var table = new Table("T");
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(20)
				.setCharacterSemantics(CharacterSemantics.Char));
		return table;
	}
}
