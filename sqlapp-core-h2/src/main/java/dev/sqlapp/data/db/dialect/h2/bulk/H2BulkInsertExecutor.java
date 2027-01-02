/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.bulk;

import java.util.List;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.IdentityGenerationType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/**
 * H2 insert with JDBC batches. H2 has no separate load interface. Values of
 * {@code GENERATED ALWAYS} identity columns are written with
 * {@code OVERRIDING SYSTEM VALUE} when the identity is kept.
 */
public class H2BulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	private final Dialect dialect;

	public H2BulkInsertExecutor(final Dialect dialect) {
		super(dialect);
		this.dialect = dialect;
	}

	@Override
	protected String createInsertSql(final Table table, final List<Column> columns) {
		if (!overridesIdentity(columns)) {
			return super.createInsertSql(table, columns);
		}
		return "INSERT INTO " + dialect.getObjectFullName(null, table.getSchemaName(), table.getName()) + " ("
				+ columns.stream().map(column -> dialect.quote(column.getName())).collect(Collectors.joining(", "))
				+ ") OVERRIDING SYSTEM VALUE VALUES ("
				+ columns.stream().map(column -> parameter(dialect, column)).collect(Collectors.joining(", ")) + ")";
	}

	static boolean overridesIdentity(final List<Column> columns) {
		return columns.stream().anyMatch(column -> column.isIdentity()
				&& column.getIdentityGenerationType() == IdentityGenerationType.Always);
	}

	static String parameter(final Dialect dialect, final Column column) {
		final var type = column.getDataType() == null || column.getDataType().isDomain() ? null
				: dialect.getDbDataType(column);
		return type == null || type.getJdbcTypeHandler() == null ? "?"
				: type.getJdbcTypeHandler().writeExpression("?", column);
	}
}
