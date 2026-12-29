/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

class SqlServerDropIndexTest {

	private static SqlFactoryRegistry registry(int version, boolean dropIfExists) {
		SqlFactoryRegistry registry = SqlServerDialectResolver.getInstance().getDialect(version, 0)
				.createSqlFactoryRegistry();
		registry.getOptions().setDropIfExists(dropIfExists);
		return registry;
	}

	private static Table table(String indexName, String column) {
		Table table = new Table("orders").setSchemaName("dbo");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("code").setDataType(DataType.INT));
		if (indexName != null) {
			Index index = new Index(indexName);
			index.getColumns().add(new Column(column));
			table.getIndexes().add(index);
		}
		return table;
	}

	private static String text(List<SqlOperation> operations) {
		return operations.stream().map(SqlOperation::getSqlText).collect(Collectors.joining(";"))
				.replaceAll("\\s+", " ").trim();
	}

	@ParameterizedTest
	@CsvSource({ "8,DROP INDEX dbo.orders.ix", "9,DROP INDEX ix ON dbo.orders", "13,DROP INDEX ix ON dbo.orders",
			"17,DROP INDEX ix ON dbo.orders" })
	void namesTheOwningTable(int version, String expected) {
		Index index = table("ix", "id").getIndexes().get("ix");
		assertEquals(expected, text(registry(version, false).createSql(index, SqlType.DROP)));
		String guarded = text(registry(version, true).createSql(index, SqlType.DROP));
		assertTrue(guarded.startsWith("IF EXISTS (SELECT 1 FROM " + (version < 9 ? "sysindexes" : "sys.indexes")),
				guarded);
		assertTrue(guarded.contains("OBJECT_ID(N'dbo.orders') AND name = N'ix')"), guarded);
		assertTrue(guarded.endsWith(expected), guarded);
	}

	@Test
	void escapesTheNameInTheGuard() {
		String sql = text(registry(16, true).createSql(table("o'ix", "id").getIndexes().get(0), SqlType.DROP));
		assertTrue(sql.contains("name = N'o''ix'"), sql);
	}

	@Test
	void requiresTheOwningTable() {
		assertThrows(IllegalArgumentException.class,
				() -> registry(16, true).createSql(new Index("ix"), SqlType.DROP));
	}

	@ParameterizedTest
	@ValueSource(ints = { 9, 13, 16 })
	void tableDifferenceDropsAndRecreates(int version) {
		var registry = registry(version, true);
		assertEquals("DROP INDEX ix ON dbo.orders",
				text(registry.createSql(table("ix", "id").diff(table(null, null)))));
		String sql = text(registry.createSql(table("ix", "id").diff(table("ix", "code"))));
		assertTrue(sql.startsWith("DROP INDEX ix ON dbo.orders;CREATE INDEX ix ON dbo.orders"), sql);
	}
}
