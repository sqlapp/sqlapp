/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.sql;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte11;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class YugabyteMergeFactoryTest {

	@Test
	void mergeUpdatesOnlyUpdateableColumns() {
		assertUpdatesOnlyName(new Yugabyte11());
		assertUpdatesOnlyName(new Yugabyte15());
	}

	private static void assertUpdatesOnlyName(final Dialect dialect) {
		final Table table = new Table("items");
		table.getColumns().add("id", c -> c.setDataType(DataType.BIGINT));
		table.getColumns().add("name", c -> c.setDataType(DataType.VARCHAR).setLength(10));
		table.getColumns().add("note", c -> c.setDataType(DataType.VARCHAR).setLength(10));
		table.getConstraints().addPrimaryKeyConstraint("pk", table.getColumns().get("id"));
		final var registry = dialect.createSqlFactoryRegistry();
		registry.getTableOptions().setUpdateableColumn(c -> c.getName().equals("name"));
		final String sql = registry.createSql(table, SqlType.MERGE).get(0).getSqlText();
		final String update = sql.substring(sql.indexOf("DO UPDATE"));
		assertTrue(update.contains("name = "), sql);
		assertFalse(update.contains("note"), sql);
	}

	@Test
	void mergeReturningResultSetSupport() {
		final Table table = new Table("items");
		final var id = table.newColumn().setName("id");
		for (final Dialect dialect : java.util.List.of(new Yugabyte11(), new Yugabyte15())) {
			assertTrue(dialect.supportsMergeReturningResultSet(), dialect.toString());
			final String rewritten = dialect.handleMergeReturningSql(table, java.util.List.of(id), "target_",
					"INSERT INTO items VALUES (?) ON CONFLICT ON CONSTRAINT uk DO UPDATE SET name = ?");
			assertTrue(rewritten.endsWith("\nRETURNING id"), rewritten);
		}
	}
}
