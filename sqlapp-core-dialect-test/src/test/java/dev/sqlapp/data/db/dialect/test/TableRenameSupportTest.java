/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.TableRenameSql;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableRenameDeclaration;
import dev.sqlapp.data.schemas.TableRenameDeclarations;
import dev.sqlapp.data.schemas.TableRenames;

/** Which databases accept declared table renames; the others report an error. */
class TableRenameSupportTest {

	private static Schema schema(final Dialect dialect, final String table) {
		final Schema schema = new Schema("S");
		schema.setDialect(dialect);
		schema.getTables().add(new Table(table));
		schema.getTable(table).getColumns().add(new Column("ID").setDataType(DataType.INT));
		return schema;
	}

	private static List<SqlOperation> rename(final Dialect dialect) {
		final TableRenames renames = TableRenames.apply(schema(dialect, "A"), schema(dialect, "B"),
				new DefaultSchemaEqualsHandler().setRenameDetection(RenameDetection.EXPLICIT)
						.setTableRenameDeclarations(TableRenameDeclarations
								.of(List.of(new TableRenameDeclaration(null, "S", "A", "B", null)))));
		return TableRenameSql.create(dialect.createSqlFactoryRegistry(), renames);
	}

	@ParameterizedTest
	@CsvSource({ "Firebird,5,0", "Db2,12,1", "Informix,14,10", "HDB,2,0",
			"Vertica,24,1", "Spanner,1,0", "Adaptive Server Enterprise,16,0" })
	void unsupportedDatabasesReportTheTableInsteadOfDroppingIt(final String product, final int major,
			final int minor) {
		final Dialect dialect = DialectResolver.getInstance().getDialect(product, major, minor);
		assertFalse(dialect.getClass() == Dialect.class, product + " is not resolved");
		assertFalse(dialect.supportsTableRename(), dialect.getClass().getName());
		final UnsupportedOperationException e = assertThrows(UnsupportedOperationException.class,
				() -> rename(dialect));
		assertTrue(e.getMessage().contains("S.A -> B"), e.getMessage());
	}

	@Test
	void mariadbRenamesTheTable() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("MariaDB", 11, 4);
		assertEquals(List.of("ALTER TABLE S.A RENAME TO S.B"), rename(dialect).stream()
				.map(operation -> operation.getSqlText().replace("`", "").replaceAll("\\s+", " ").trim()).toList());
	}

	@Test
	void tidbRenamesTheTable() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("TiDB", 7, 5);
		assertTrue(dialect.supportsTableRename());
		assertEquals(List.of("ALTER TABLE S.A RENAME TO S.B"), rename(dialect).stream()
				.map(operation -> operation.getSqlText().replace("`", "").replaceAll("\\s+", " ").trim()).toList());
	}

	@Test
	void cockroachRenamesTheTable() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("CockroachDB", 25, 4);
		assertTrue(dialect.supportsTableRename());
		assertEquals(List.of("ALTER TABLE S.A RENAME TO B"), rename(dialect).stream()
				.map(operation -> operation.getSqlText().replace("\"", "").replaceAll("\\s+", " ").trim()).toList());
	}
}
