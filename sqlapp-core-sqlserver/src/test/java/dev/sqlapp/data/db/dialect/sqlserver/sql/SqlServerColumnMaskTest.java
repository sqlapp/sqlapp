/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

class SqlServerColumnMaskTest {
	private static Table table(String mask) {
		final var table = new Table("items].名").setSchemaName("sales].schema");
		table.getColumns().add(new Column("value].名").setDataType(DataType.VARCHAR).setLength(30)
				.setMaskingFunction(mask).setDefaultValue("'old'").setNotNull(true));
		return table;
	}

	private static List<SqlOperation> alter(int major, Table before, Table after) {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
				.createSqlFactoryRegistry();
		return registry.getSqlFactory(after, SqlType.ALTER).createDiffSql(before.diff(after));
	}

	private static String onlySql(List<SqlOperation> operations) {
		assertEquals(1, operations.size());
		assertEquals(SqlType.ALTER, operations.getFirst().getSqlType());
		return operations.getFirst().getSqlText().replaceAll("\\s+", " ").trim();
	}

	@ParameterizedTest
	@ValueSource(ints = {13, 14, 15, 16, 17})
	void addsReplacesAndDropsMasksWithoutRewritingTypeOrDefault(int major) throws Exception {
		final var before = table(null);
		final var masked = table("partial(1,\"秘'密\",1)");
		final String originalXml = before.asXml(), targetXml = masked.asXml();
		final String prefix = "ALTER TABLE [sales]].schema].[items]].名] ALTER COLUMN [value]].名] ";
		assertEquals(prefix + "ADD MASKED WITH ( FUNCTION = N'partial(1,\"秘''密\",1)' )",
				onlySql(alter(major, before, masked)));
		final var changed = table("default()");
		assertEquals(prefix + "ADD MASKED WITH ( FUNCTION = N'default()' )", onlySql(alter(major, masked, changed)));
		assertEquals(prefix + "DROP MASKED", onlySql(alter(major, changed, before)));
		assertEquals(originalXml, before.asXml()); assertEquals(targetXml, masked.asXml());
		assertTrue(alter(major, masked, masked.clone()).isEmpty());
		final Table restored = SchemaUtils.readXml(new StringReader(masked.asXml()));
		assertEquals(masked.getColumns().getFirst().getMaskingFunction(), restored.getColumns().getFirst().getMaskingFunction());
		assertEquals(onlySql(alter(major, before, masked)), onlySql(alter(major, before, restored)));
	}

	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12})
	void refusesMaskChangesBefore2016(int major) {
		assertThrows(IllegalArgumentException.class, () -> alter(major, table(null), table("default()")));
		assertThrows(IllegalArgumentException.class, () -> alter(major, table("default()"), table(null)));
	}

	@Test
	void refusesMixedColumnChangesAndBlankMask() {
		final var before = table(null);
		final var after = table("default()"); after.getColumns().getFirst().setLength(40);
		assertThrows(IllegalArgumentException.class, () -> alter(17, before, after));
		assertThrows(IllegalArgumentException.class, () -> alter(17, before, table(" \t")));
		assertEquals("ALTER TABLE [sales]].schema].[items]].名] ALTER COLUMN [value]].名] DROP MASKED",
				onlySql(alter(17, table("default()"), table(""))));
	}

	@Test
	void createsUnicodeFunctionLiteralAndRejectsBlankFunction() {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 17, 0, 0)
				.createSqlFactoryRegistry();
		assertTrue(registry.createSqlRequired(table("partial(1,\"秘'密\",1)"), SqlType.CREATE)
				.getFirst().getSqlText().contains("N'partial(1,\"秘''密\",1)'"));
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(table(" \t"), SqlType.CREATE));
		final var computed = table("default()");
		computed.getColumns().getFirst().setFormula("'computed'");
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(computed, SqlType.CREATE));
	}
}
