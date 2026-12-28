/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * A factory that does not write a predicate or included columns rejects them
 * instead of leaving them out of the SQL.
 */
class CreateIndexFeatureCheckTest {

	private final SqlFactoryRegistry registry = new Dialect(null) {
	}.createSqlFactoryRegistry();

	private static Table table(final Index index) {
		final Table table = new Table("emp");
		table.getColumns().add(new Column("dept_id"));
		table.getColumns().add(new Column("name"));
		index.getColumns().add("dept_id");
		table.getIndexes().add(index);
		return table;
	}

	@Test
	void plainIndexIsCreated() {
		final Index index = new Index("ix_emp_dept");
		table(index);
		final SqlFactory<Index> factory = registry.getSqlFactory(index, SqlType.CREATE);
		assertEquals(1, factory.createSql(index).size());
	}

	@Test
	void predicateAndIncludedColumnsAreRejected() {
		final Index partial = new Index("ix_active");
		partial.setWhere("deleted_at IS NULL");
		table(partial);
		final SqlFactory<Index> factory = registry.getSqlFactory(partial, SqlType.CREATE);
		final String where = assertThrows(IllegalArgumentException.class, () -> factory.createSql(partial))
				.getMessage();
		assertTrue(where.contains("ix_active") && where.contains("WHERE predicate"), where);

		final Index covering = new Index("ix_cover");
		covering.getIncludedColumns().add("name");
		table(covering);
		final String includes = assertThrows(IllegalArgumentException.class, () -> factory.createSql(covering))
				.getMessage();
		assertTrue(includes.contains("included columns"), includes);
	}

	@Test
	void tableCreationRejectsThemToo() {
		final Index partial = new Index("ix_active");
		partial.setWhere("deleted_at IS NULL");
		final Table table = table(partial);
		final SqlFactory<Table> factory = registry.getSqlFactory(table, SqlType.CREATE);
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(table));
	}
}
