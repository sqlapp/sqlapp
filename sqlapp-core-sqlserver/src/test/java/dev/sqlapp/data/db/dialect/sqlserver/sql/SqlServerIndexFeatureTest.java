/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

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

/**
 * WHERE needs SQL Server 2008 and INCLUDE 2005; earlier versions reject them.
 */
class SqlServerIndexFeatureTest {

	private static Index index(final String where, final String... includes) {
		final Table table = new Table("emp");
		table.getColumns().add(new Column("dept_id"));
		table.getColumns().add(new Column("name"));
		final Index index = new Index("ix_emp");
		index.getColumns().add("dept_id");
		index.getIncludedColumns().add(includes);
		index.setWhere(where);
		table.getIndexes().add(index);
		return index;
	}

	private static String sql(final int major, final Index index) {
		final Dialect dialect = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0);
		return String.join(";", dialect.createSqlFactoryRegistry().createSql(index, SqlType.CREATE).stream()
				.map(SqlOperation::getSqlText).toList());
	}

	@Test
	void versionBoundaries() {
		final String filtered = sql(10, index("dept_id > 0", "name"));
		assertTrue(filtered.contains("INCLUDE") && filtered.contains("WHERE dept_id > 0"), filtered);
		final String included = sql(9, index(null, "name"));
		assertTrue(included.contains("INCLUDE"), included);
		assertTrue(assertThrows(IllegalArgumentException.class, () -> sql(9, index("dept_id > 0"))).getMessage()
				.contains("WHERE predicate"));
		assertTrue(assertThrows(IllegalArgumentException.class, () -> sql(8, index(null, "name"))).getMessage()
				.contains("included columns"));
	}
}
