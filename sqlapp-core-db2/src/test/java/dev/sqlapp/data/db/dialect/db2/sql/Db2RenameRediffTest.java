/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ColumnRenameDeclaration;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.ColumnRenameDetection;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * The Db2 schema and catalog factories diff their own copies of the models
 * again; they must keep the caller's equals handler, or declared column renames
 * turn into DROP and ADD.
 */
class Db2RenameRediffTest {

	private static final String RENAME = "ALTER TABLE \"APP\".\"CUSTOMER\" RENAME COLUMN \"LEGACY_CODE\" TO \"CODE\"";

	private static Catalog catalog(final String column) {
		final Catalog catalog = new Catalog(null);
		catalog.setProductName("DB2");
		catalog.setProductMajorVersion(12);
		catalog.setProductMinorVersion(1);
		final Schema schema = new Schema("APP");
		catalog.getSchemas().add(schema);
		final Table table = new Table("CUSTOMER");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		table.getColumns().add(new Column(column).setDataType(DataType.VARCHAR).setLength(10));
		schema.getTables().add(table);
		return catalog;
	}

	@Test
	void declaredRenamesSurviveTheNativeRediff() {
		final DefaultSchemaEqualsHandler handler = new DefaultSchemaEqualsHandler()
				.setColumnRenameDetection(ColumnRenameDetection.EXPLICIT)
				.setColumnRenameDeclarations(ColumnRenameDeclarations.of(
						List.of(new ColumnRenameDeclaration(null, "APP", "CUSTOMER", "LEGACY_CODE", "CODE", null))));
		final SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect("DB2", 12, 1, 0)
				.createSqlFactoryRegistry();
		final DbObjectDifference catalogDifference = catalog("LEGACY_CODE").diff(catalog("CODE"), handler);
		assertEquals(List.of(RENAME), sql(registry, catalogDifference));
		final Schema before = catalog("LEGACY_CODE").getSchemas().get("APP");
		final Schema after = catalog("CODE").getSchemas().get("APP");
		assertEquals(List.of(RENAME), sql(registry, before.diff(after, handler)));
	}

	private static List<String> sql(final SqlFactoryRegistry registry, final DbObjectDifference difference) {
		return registry.getSqlFactory(difference).createDiffSql(difference).stream().map(SqlOperation::getSqlText)
				.toList();
	}
}
