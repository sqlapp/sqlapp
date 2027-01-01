/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2014TypeReader;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;

class SqlServerTableTypeSqlTest {
	private static Type type() {
		var type = new Type("batch].名").setSchemaName("sales].名");
		type.getColumns().add(new TypeColumn("z].名").setDataType(DataType.NVARCHAR).setLength(16));
		type.getColumns().add(new TypeColumn("a").setDataType(DataType.DECIMAL).setLength(35).setScale(9).setNotNull(true));
		type.getColumns().add(new TypeColumn("moment").setDataType(DataType.TIMESTAMP).setLength(0));
		return type;
	}
	private static String sql(Type type, int major, SqlType operation) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0).createSqlFactoryRegistry()
				.createSqlRequired(type, operation).getFirst().getSqlText().replaceAll("\\s+", " ").trim();
	}

	@ParameterizedTest
	@ValueSource(ints = {10, 11, 12, 13, 14, 15, 16, 17})
	void createsBasicColumnsInDeclaredOrderAndQuotesDrop(int major) {
		assertEquals("CREATE TYPE [sales]].名].[batch]].名] AS TABLE ( [z]].名] NVARCHAR(16) NULL, [a] DECIMAL(35,9) NOT NULL, [moment] DATETIME2(0) NULL )",
				sql(type(), major, SqlType.CREATE));
		assertEquals("DROP TYPE [sales]].名].[batch]].名]", sql(type(), major, SqlType.DROP));
	}

	@Test
	void preservesExplicitDefinitionInsteadOfReconstructingUnsupportedFeatures() {
		var type = type().setDefinition("CREATE TYPE dbo.batch AS TABLE (id int PRIMARY KEY)");
		type.getSpecifics().put("has_indexes", "true");
		assertEquals("CREATE TYPE dbo.batch AS TABLE (id int PRIMARY KEY)", sql(type, 17, SqlType.CREATE));
	}

	@Test
	void rejectsUnknownOrUnsupportedMetadataAndColumnProperties() {
		for (String flag : List.of("has_indexes", "has_checks", "has_computed_columns", "is_memory_optimized")) {
			var type = type(); type.getSpecifics().put(flag, "true");
			assertThrows(IllegalArgumentException.class, () -> sql(type, 17, SqlType.CREATE));
		}
		var metadata = type().setId("123");
		assertThrows(IllegalArgumentException.class, () -> sql(metadata, 17, SqlType.CREATE));
		var checked = type(); checked.getColumns().getFirst().setCheck("1=1");
		assertThrows(IllegalArgumentException.class, () -> sql(checked, 17, SqlType.CREATE));
		var alias = type(); alias.getColumns().getFirst().setDomainName("alias");
		assertThrows(IllegalArgumentException.class, () -> sql(alias, 17, SqlType.CREATE));
	}

	@Test
	void registersFrom2008AndGatesMemoryCatalogAt2014() {
		var resolver = DialectResolver.getInstance();
		assertFalse(resolver.getDialect("Microsoft SQL Server", 9, 0, 0).createSqlFactoryRegistry()
				.getSqlFactory(type(), SqlType.CREATE) instanceof SqlServer2008CreateTypeFactory);
		for (int major : new int[] {10, 11, 12, 17})
			assertEquals(major >= 12, resolver.getDialect("Microsoft SQL Server", major, 0, 0).getCatalogReader()
					.getSchemaReader().getTypeReader() instanceof SqlServer2014TypeReader);
		var reader = resolver.getDialect("Microsoft SQL Server", 17, 0, 0).getCatalogReader().getSchemaReader().getTypeReader();
		reader.setSchemaName("sales"); reader.setObjectName("batch.with.dot");
		assertEquals("sales", reader.getSchemaName()); assertEquals("batch.with.dot", reader.getObjectName());
	}
}
