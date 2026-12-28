/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/** INCLUDE needs PostgreSQL 11; partial indexes are older. */
class PostgresIndexFeatureTest {

	private static String sql(final int major, final String where, final String... includes) {
		final Table table = new Table("emp");
		table.getColumns().add(new Column("dept_id"));
		table.getColumns().add(new Column("name"));
		final Index index = new Index("ix_emp");
		index.getColumns().add("dept_id");
		index.getIncludedColumns().add(includes);
		index.setWhere(where);
		table.getIndexes().add(index);
		final Dialect dialect = DialectResolver.getInstance().getDialect("PostgreSQL", major, 0);
		return String.join(";", dialect.createSqlFactoryRegistry().createSql(index, SqlType.CREATE).stream()
				.map(SqlOperation::getSqlText).toList());
	}

	@Test
	void versionBoundaries() {
		final String eleven = sql(11, "dept_id > 0", "name");
		assertTrue(eleven.contains("INCLUDE") && eleven.contains("WHERE dept_id > 0"), eleven);
		final String ten = sql(10, "dept_id > 0");
		assertTrue(ten.contains("WHERE dept_id > 0"), ten);
		assertTrue(assertThrows(IllegalArgumentException.class, () -> sql(10, null, "name")).getMessage()
				.contains("included columns"));
	}
}
